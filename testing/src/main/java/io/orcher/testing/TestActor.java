package io.orcher.testing;

import com.google.protobuf.ByteString;
import io.orcher.ActorOperationFailedException;
import io.orcher.OperationRef;
import io.orcher.TypeOf;
import io.orcher.internal.ActorsRunner;
import io.orcher.internal.Codec;
import io.orcher.internal.Registry;
import io.orcher.internal.Registry.ActorDefinition;
import io.orcher.internal.Registry.OperationDefinition;
import io.orcher.internal.proto.host.ActorOperation;
import io.orcher.internal.proto.host.ActorResult;
import io.orcher.internal.proto.host.DeleteState;
import io.orcher.internal.proto.host.GetState;
import io.orcher.internal.proto.host.ListStateKeys;
import io.orcher.internal.proto.host.SetState;
import io.orcher.internal.proto.host.StateDeleted;
import io.orcher.internal.proto.host.StateEntry;
import io.orcher.internal.proto.host.StateKeys;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * One actor in memory, which keeps its state between operations.
 *
 * <pre>{@code
 * var cart = TestActor.of(new Cart(), "user-1");
 * assertEquals(1, cart.invoke(Cart::addItem, "tea"));
 * }</pre>
 *
 * @param <T> the actor's class
 */
@SuppressWarnings("overloads") // only a lambda is ambiguous, and those are refused
public final class TestActor<T> {
    private static final Codec CODEC = new Codec(Codec.DEFAULT_MAPPER);

    private final Registry registry = Registry.load();
    private final ActorDefinition definition;
    private final String key;
    private final Memory memory = new Memory();
    private final ActorsRunner runner;
    private int calls;

    private TestActor(Object instance, String key) {
        this.key = key;
        definition = registry.actor(instance.getClass());
        runner =
                new ActorsRunner(
                        List.of(definition),
                        Map.of(definition.name, instance),
                        CODEC,
                        List.of(),
                        (ActorsRunner.Actors) memory);
    }

    /**
     * The actor that has {@code key}, with no state.
     *
     * @param instance what its operations run on, an object of a class marked {@link
     *     io.orcher.Actor}
     */
    public static <T> TestActor<T> of(T instance, String key) {
        return new TestActor<>(instance, key);
    }

    /** Runs an operation on the actor. */
    public <I, O> O invoke(OperationRef.Method<T, I, O> operation, I input) {
        return call(operation, input);
    }

    /** Runs an operation on the actor. */
    public <I> void invoke(OperationRef.ActionMethod<T, I> operation, I input) {
        call(operation, input);
    }

    /** Runs an operation on the actor. */
    public <O> O invoke(OperationRef.NoInputMethod<T, O> operation) {
        return call(operation, null);
    }

    /** Runs an operation on the actor. */
    public void invoke(OperationRef.NoInputActionMethod<T> operation) {
        call(operation, null);
    }

    @SuppressWarnings("unchecked") // the processor took both types from one method
    private <O> O call(OperationRef operation, Object input) {
        OperationDefinition called = registry.operation(operation);
        String what = "operation \"" + called.name + "\"";
        calls++;
        ActorResult result =
                runner.run(
                        ActorOperation.newBuilder()
                                .setOperationId("test-operation-" + calls)
                                .setExecutionId("test-execution-" + calls)
                                .setActorName(definition.name)
                                .setKey(key)
                                .setOperation(called.name)
                                .setPayload(
                                        Codec.payload(CODEC.encode(input, "the input of " + what)))
                                .build());
        if (result.hasFailure()) {
            throw new ActorOperationFailedException(
                    definition.name,
                    key,
                    called.name,
                    result.getFailure().getMessage(),
                    result.getFailure().getErrorType());
        }
        return (O)
                CODEC.decode(result.getValue().getData(), called.output(), "the result of " + what);
    }

    /** What the actor keeps under {@code stateKey}. */
    public <V> Optional<V> getState(String stateKey, Class<V> type) {
        return state(stateKey, type);
    }

    /** {@link #getState(String, Class)} for a type with arguments. */
    public <V> Optional<V> getState(String stateKey, TypeOf<V> type) {
        return state(stateKey, type.type());
    }

    @SuppressWarnings("unchecked") // the caller gave the type
    private <V> Optional<V> state(String stateKey, Type type) {
        ByteString data = memory.state.getOrDefault(stateKey, ByteString.EMPTY);
        return Optional.ofNullable((V) CODEC.decode(data, type, "the state \"" + stateKey + "\""));
    }

    /** Has the actor keep {@code value}, for a test that starts from there. */
    public void setState(String stateKey, Object value) {
        memory.state.put(stateKey, CODEC.encode(value, "the state \"" + stateKey + "\""));
    }

    /** What the actor's operations wrote to a stream, in order. */
    public <V> List<V> streamValues(String stream, Class<V> type) {
        return memory.values(CODEC, stream, type);
    }

    private static final class Memory extends MemoryStreams implements ActorsRunner.Actors {
        private final Map<String, ByteString> state = new ConcurrentSkipListMap<>();

        @Override
        public StateEntry getState(GetState call) {
            ByteString value = state.get(call.getStateKey());
            return StateEntry.newBuilder()
                    .setFound(value != null)
                    .setValue(value == null ? ByteString.EMPTY : value)
                    .build();
        }

        @Override
        public void setState(SetState call) {
            state.put(call.getStateKey(), call.getValue());
        }

        @Override
        public StateDeleted deleteState(DeleteState call) {
            return StateDeleted.newBuilder()
                    .setDeleted(state.remove(call.getStateKey()) != null)
                    .build();
        }

        @Override
        public StateKeys listStateKeys(ListStateKeys call) {
            return StateKeys.newBuilder()
                    .addAllKeys(
                            state.keySet().stream()
                                    .filter(k -> k.startsWith(call.getPrefix()))
                                    .toList())
                    .build();
        }
    }
}
