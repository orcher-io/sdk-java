package io.orcher.internal;

import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.ActorContext;
import io.orcher.ActorState;
import io.orcher.ApplicationException;
import io.orcher.Interceptor;
import io.orcher.SharedActorContext;
import io.orcher.StreamWriter;
import io.orcher.TypeOf;
import io.orcher.internal.Registry.ActorDefinition;
import io.orcher.internal.Registry.OperationDefinition;
import io.orcher.internal.proto.host.ActorOperation;
import io.orcher.internal.proto.host.ActorOperationRef;
import io.orcher.internal.proto.host.ActorResult;
import io.orcher.internal.proto.host.DeleteState;
import io.orcher.internal.proto.host.GetState;
import io.orcher.internal.proto.host.ListStateKeys;
import io.orcher.internal.proto.host.SetState;
import io.orcher.internal.proto.host.StateDeleted;
import io.orcher.internal.proto.host.StateEntry;
import io.orcher.internal.proto.host.StateKeys;
import io.orcher.internal.proto.host.StateScope;
import io.orcher.internal.proto.host.StreamAppend;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.FailureCode;
import java.lang.reflect.Type;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Runs operations on actors. */
public final class ActorsRunner {
    private static final System.Logger LOG = System.getLogger("io.orcher.Actor");

    /** What a running operation asks of the worker's host. */
    public interface Actors extends Streams {
        StateEntry getState(GetState call)
                throws CoreException, InterruptedException, InvalidProtocolBufferException;

        void setState(SetState call) throws CoreException, InterruptedException;

        StateDeleted deleteState(DeleteState call)
                throws CoreException, InterruptedException, InvalidProtocolBufferException;

        StateKeys listStateKeys(ListStateKeys call)
                throws CoreException, InterruptedException, InvalidProtocolBufferException;
    }

    /** By actor and then by operation. */
    private final Map<String, Map<String, OperationDefinition>> operations = new HashMap<>();

    /** The object that each actor's operations run on. */
    private final Map<String, Object> instances;

    private final Codec codec;
    private final Within<SharedActorContext> within;
    private final Actors host;

    /** The threads that operations run on. */
    private final Set<Thread> running = new HashSet<>();

    private boolean stopping;

    public ActorsRunner(
            Collection<ActorDefinition> actors,
            Map<String, Object> instances,
            Codec codec,
            List<Interceptor> interceptors,
            Actors host) {
        for (ActorDefinition actor : actors) {
            var byName = new HashMap<String, OperationDefinition>();
            actor.operations().forEach(operation -> byName.put(operation.name, operation));
            operations.put(actor.name, byName);
        }
        this.instances = instances;
        this.codec = codec;
        within = Within.operations(interceptors);
        this.host = host;
    }

    public ActorsRunner(
            Collection<ActorDefinition> actors,
            Map<String, Object> instances,
            Codec codec,
            List<Interceptor> interceptors,
            Host host) {
        this(actors, instances, codec, interceptors, (Actors) host);
    }

    /** Interrupts every running operation, and those that start later. */
    public void stopAll() {
        synchronized (running) {
            stopping = true;
            running.forEach(Thread::interrupt);
        }
    }

    /** Runs one operation on this thread. */
    public ActorResult run(ActorOperation operation) {
        var result =
                ActorResult.newBuilder()
                        .setOperationId(operation.getOperationId())
                        .setExecutionId(operation.getExecutionId());
        String actor = operation.getActorName();
        OperationDefinition definition =
                operations.getOrDefault(actor, Map.of()).get(operation.getOperation());
        if (definition == null) {
            String message =
                    "this worker has no operation \"%s\" on actor \"%s\""
                            .formatted(operation.getOperation(), actor);
            return result.setFailure(
                            Failure.newBuilder()
                                    .setMessage(message)
                                    .setCode(FailureCode.FAILURE_CODE_APPLICATION))
                    .build();
        }
        Thread thread = Thread.currentThread();
        synchronized (running) {
            running.add(thread);
            if (stopping) {
                thread.interrupt();
            }
        }
        try {
            var context = new Context(operation);
            result.setValue(
                    Codec.payload(
                            definition.invoke(
                                    codec,
                                    List.of(operation.getPayload()),
                                    context,
                                    within,
                                    (ctx, input) ->
                                            definition.code.run(
                                                    instances.get(actor),
                                                    actorContext(definition, ctx),
                                                    input))));
        } catch (Throwable e) {
            log(operation, e);
            result.setFailure(Failures.of(e));
        } finally {
            synchronized (running) {
                running.remove(thread);
                // It is not interrupted from here on, so the result can be reported.
                Thread.interrupted();
            }
        }
        return result.build();
    }

    private static ActorContext actorContext(
            OperationDefinition definition, SharedActorContext ctx) {
        if (ctx instanceof ActorContext actor) {
            return actor;
        }
        throw new IllegalArgumentException(
                "an interceptor gave operation \""
                        + definition.name
                        + "\" a context other than its own");
    }

    private static void log(ActorOperation operation, Throwable thrown) {
        // One that the operation names itself is no surprise.
        boolean expected = Failures.find(thrown, ApplicationException.class) != null;
        LOG.log(
                expected ? System.Logger.Level.DEBUG : System.Logger.Level.WARNING,
                () ->
                        LogLine.of(
                                "operation \"%s\" failed on actor \"%s\", key \"%s\", execution id %s"
                                        .formatted(
                                                operation.getOperation(),
                                                operation.getActorName(),
                                                operation.getKey(),
                                                operation.getExecutionId())),
                thrown);
    }

    /** What one operation works through. */
    private final class Context implements ActorContext, ActorState {
        private final ActorOperation operation;
        private final StateScope scope;

        Context(ActorOperation operation) {
            this.operation = operation;
            scope =
                    StateScope.newBuilder()
                            .setActorName(operation.getActorName())
                            .setKey(operation.getKey())
                            .setExecutionId(operation.getExecutionId())
                            .setOperationId(operation.getOperationId())
                            .build();
        }

        @Override
        public String actorName() {
            return operation.getActorName();
        }

        @Override
        public String key() {
            return operation.getKey();
        }

        @Override
        public String operationName() {
            return operation.getOperation();
        }

        @Override
        public String executionId() {
            return operation.getExecutionId();
        }

        @Override
        public ActorState state() {
            return this;
        }

        @Override
        public StreamWriter stream(String name) {
            var by =
                    ActorOperationRef.newBuilder()
                            .setOperationId(operation.getOperationId())
                            .setExecutionId(operation.getExecutionId())
                            .build();
            return host.writer(
                    name, codec, () -> StreamAppend.newBuilder().setActorOperation(by), () -> {});
        }

        private ByteString entry(String key) {
            var call = GetState.newBuilder().setScope(scope).setStateKey(key).build();
            return Errors.asking(() -> host.getState(call)).getValue();
        }

        private static String what(String key) {
            return "the actor's state \"" + key + "\"";
        }

        @SuppressWarnings("unchecked") // it is read as the type the caller gave
        private <T> Optional<T> read(String key, Type type) {
            return Optional.ofNullable((T) codec.decode(entry(key), type, what(key)));
        }

        @Override
        public <T> Optional<T> get(String key, Class<T> type) {
            return read(key, type);
        }

        @Override
        public <T> Optional<T> get(String key, TypeOf<T> type) {
            return read(key, type.type());
        }

        @Override
        public boolean exists(String key) {
            return !entry(key).isEmpty();
        }

        @Override
        public List<String> list(String prefix) {
            var call = ListStateKeys.newBuilder().setScope(scope).setPrefix(prefix).build();
            return List.copyOf(Errors.asking(() -> host.listStateKeys(call)).getKeysList());
        }

        @Override
        public void set(String key, Object value) {
            var call =
                    SetState.newBuilder()
                            .setScope(scope)
                            .setStateKey(key)
                            .setValue(codec.encode(value, what(key)))
                            .build();
            Errors.asking(
                    () -> {
                        host.setState(call);
                        return null;
                    });
        }

        @Override
        public boolean delete(String key) {
            var call = DeleteState.newBuilder().setScope(scope).setStateKey(key).build();
            return Errors.asking(() -> host.deleteState(call)).getDeleted();
        }
    }
}
