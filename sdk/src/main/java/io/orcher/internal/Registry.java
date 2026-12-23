package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.ApplicationException;
import io.orcher.Definitions;
import io.orcher.Interceptor;
import io.orcher.OrcherException;
import io.orcher.RetryPolicy;
import io.orcher.TypeOf;
import io.orcher.WorkflowContext;
import io.orcher.internal.proto.kernel.Payload;
import java.io.Serializable;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.function.Supplier;

/** Every workflow and task the program defines. */
public final class Registry implements Definitions.Registry {
    /** The lines that a build without the processor lacks. */
    public static final String SETUP =
            "The ORCHER annotation processor writes the list of them when the program is compiled."
                    + " Add it to the build. Gradle:"
                    + " annotationProcessor(\"io.orcher:orcher-processor:<version>\"). Maven: list"
                    + " io.orcher:orcher-processor under annotationProcessorPaths of"
                    + " maven-compiler-plugin";

    /** A task or a workflow. */
    public abstract static sealed class Definition {
        public final String name;
        public final Class<?> owner;
        final String method;
        final Type input;
        final Type output;

        private Definition(
                String name, Class<?> owner, String method, TypeOf<?> input, TypeOf<?> output) {
            this.name = name;
            this.owner = owner;
            this.method = method;
            this.input = input == null ? null : input.type();
            this.output = output == null ? null : output.type();
        }

        public final Type input() {
            return input;
        }

        public final Type output() {
            return output;
        }

        /** What a definition's code does with its input. */
        @FunctionalInterface
        interface Body {
            Object run(Object input) throws Exception;
        }

        /**
         * Runs {@code code} on an input as the protocol carries it, within the interceptors, and
         * returns what it did so.
         */
        final <C> ByteString invoke(
                Codec codec, List<Payload> given, C ctx, Within<C> within, Interceptor.Next<C> code)
                throws Exception {
            String what = kind() + " \"" + name + "\"";
            Object value;
            try {
                value = codec.decode(Codec.first(given), input, "the input of " + what);
            } catch (OrcherException e) {
                // Another attempt would be given the same.
                throw ApplicationException.nonRetryable("InvalidInput", e.getMessage(), e);
            }
            Object result = within.run(ctx, value, code, what, input, output);
            try {
                return codec.encode(result, "the result of " + what);
            } catch (OrcherException e) {
                throw ApplicationException.nonRetryable("InvalidResult", e.getMessage(), e);
            }
        }

        /** What it is, in a word. */
        abstract String kind();

        /** Whether this program has its code. */
        public abstract boolean runsHere();

        /** Where it is defined, for messages. */
        public final String site() {
            return owner.getName() + "." + method;
        }
    }

    public static final class WorkflowDefinition extends Definition
            implements Definitions.WorkflowEntry {
        final Definitions.WorkflowCode code;

        private WorkflowDefinition(
                String name,
                Class<?> owner,
                String method,
                TypeOf<?> input,
                TypeOf<?> output,
                Definitions.WorkflowCode code) {
            super(name, owner, method, input, output);
            this.code = code;
        }

        @Override
        String kind() {
            return "workflow";
        }

        @Override
        public boolean runsHere() {
            return code != null;
        }
    }

    /** A query or an update. */
    public static final class HandlerDefinition extends Definition {
        private final String kind;
        private final Definitions.WorkflowCode code;

        private HandlerDefinition(
                String kind,
                String name,
                Class<?> owner,
                String method,
                TypeOf<?> input,
                TypeOf<?> output,
                Definitions.WorkflowCode code) {
            super(name, owner, method, input, output);
            this.kind = kind;
            this.code = code;
        }

        @Override
        String kind() {
            return kind;
        }

        @Override
        public boolean runsHere() {
            return code != null;
        }

        ByteString answer(Codec codec, List<Payload> args, WorkflowContext ctx) throws Exception {
            return answer(codec, args, value -> code.run(ctx, value));
        }

        /** Answers with {@code body}. */
        ByteString answer(Codec codec, List<Payload> args, Body body) throws Exception {
            String what = kind + " \"" + name + "\"";
            Object value;
            try {
                value = codec.decode(Codec.first(args), input, "the argument of " + what);
            } catch (OrcherException e) {
                throw new Run.Rejected(e.getMessage());
            }
            return codec.encode(body.run(value), "the answer of " + what);
        }
    }

    /** An operation on an actor. */
    public static final class OperationDefinition extends Definition {
        public final boolean shared;
        final Definitions.OperationCode code;

        private OperationDefinition(
                Class<?> owner,
                String name,
                String method,
                boolean shared,
                TypeOf<?> input,
                TypeOf<?> output,
                Definitions.OperationCode code) {
            super(name, owner, method, input, output);
            this.shared = shared;
            this.code = code;
        }

        @Override
        String kind() {
            return "operation";
        }

        @Override
        public boolean runsHere() {
            return code != null;
        }
    }

    /** An actor and its operations. */
    public static final class ActorDefinition implements Definitions.ActorEntry {
        public final String name;
        public final Class<?> owner;

        /** Makes the object its operations run on; null when the program gives one. */
        public final Supplier<?> create;

        private final Map<MethodRefs.Method, OperationDefinition> byMethod;
        private final List<OperationDefinition> operations = new ArrayList<>();

        private ActorDefinition(
                String name,
                Class<?> owner,
                Supplier<?> create,
                Map<MethodRefs.Method, OperationDefinition> byMethod) {
            this.name = name;
            this.owner = owner;
            this.create = create;
            this.byMethod = byMethod;
        }

        /** Whether this program has its code. */
        public boolean runsHere() {
            return !owner.isInterface();
        }

        public List<OperationDefinition> operations() {
            return operations;
        }

        @Override
        public ActorDefinition operation(
                String name,
                String method,
                boolean shared,
                TypeOf<?> input,
                TypeOf<?> output,
                Definitions.OperationCode code) {
            var definition =
                    new OperationDefinition(owner, name, method, shared, input, output, code);
            operations.add(definition);
            byMethod.put(new MethodRefs.Method(owner.getName(), method), definition);
            return this;
        }
    }

    public static final class TaskDefinition extends Definition implements Definitions.TaskEntry {
        final Definitions.TaskCode code;
        private final TypeOf<?> inputType;
        private final TypeOf<?> outputType;
        boolean onInstance;
        RetryPolicy retryPolicy = RetryPolicy.defaults();
        Duration timeout = Duration.ofMinutes(5);

        /** Null when the code need not heartbeat. */
        Duration heartbeatTimeout;

        int priority;

        private TaskDefinition(
                String name,
                Class<?> owner,
                String method,
                TypeOf<?> input,
                TypeOf<?> output,
                Definitions.TaskCode code) {
            super(name, owner, method, input, output);
            this.inputType = input;
            this.outputType = output;
            this.code = code;
        }

        @Override
        String kind() {
            return "task";
        }

        @Override
        public boolean runsHere() {
            return code != null;
        }

        /** The same task, run by {@code code}. */
        public TaskDefinition with(Definitions.TaskCode code) {
            var copy = new TaskDefinition(name, owner, method, inputType, outputType, code);
            copy.retryPolicy = retryPolicy;
            copy.timeout = timeout;
            copy.heartbeatTimeout = heartbeatTimeout;
            copy.priority = priority;
            return copy;
        }

        public void retry(RetryPolicy policy) {
            retryPolicy = policy;
        }

        public boolean isOnInstance() {
            return onInstance;
        }

        @Override
        public TaskDefinition onInstance() {
            onInstance = true;
            return this;
        }

        @Override
        public TaskDefinition retry(
                int maxAttempts,
                long initialIntervalMillis,
                long maxIntervalMillis,
                double backoffCoefficient,
                String... nonRetryableErrorTypes) {
            retryPolicy =
                    RetryPolicy.maxAttempts(maxAttempts)
                            .initialInterval(Duration.ofMillis(initialIntervalMillis))
                            .maxInterval(Duration.ofMillis(maxIntervalMillis))
                            .backoffCoefficient(backoffCoefficient)
                            .nonRetryableErrorTypes(nonRetryableErrorTypes);
            return this;
        }

        @Override
        public TaskDefinition timeout(long millis) {
            timeout = Duration.ofMillis(millis);
            return this;
        }

        @Override
        public TaskDefinition heartbeatTimeout(long millis) {
            heartbeatTimeout = Duration.ofMillis(millis);
            return this;
        }

        @Override
        public TaskDefinition priority(int priority) {
            this.priority = priority;
            return this;
        }
    }

    private final List<WorkflowDefinition> workflows = new ArrayList<>();
    private final List<TaskDefinition> tasks = new ArrayList<>();
    private final List<ActorDefinition> actors = new ArrayList<>();
    private final Map<MethodRefs.Method, OperationDefinition> operationsByMethod = new HashMap<>();
    private final List<HandlerDefinition> queries = new ArrayList<>();
    private final List<HandlerDefinition> updates = new ArrayList<>();
    private final Map<MethodRefs.Method, HandlerDefinition> queriesByMethod = new HashMap<>();
    private final Map<MethodRefs.Method, HandlerDefinition> updatesByMethod = new HashMap<>();
    private final Map<MethodRefs.Method, WorkflowDefinition> workflowsByMethod = new HashMap<>();
    private final Map<MethodRefs.Method, TaskDefinition> tasksByMethod = new HashMap<>();

    /** What the program defines, as its class loader finds it. */
    public static Registry load() {
        var registry = new Registry();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        for (Definitions definitions :
                ServiceLoader.load(
                        Definitions.class,
                        loader == null ? Registry.class.getClassLoader() : loader)) {
            definitions.define(registry);
        }
        return registry;
    }

    public List<WorkflowDefinition> workflows() {
        return workflows;
    }

    public List<TaskDefinition> tasks() {
        return tasks;
    }

    public List<ActorDefinition> actors() {
        return actors;
    }

    @Override
    public ActorDefinition actor(String name, Class<?> owner, Supplier<?> create) {
        var definition = new ActorDefinition(name, owner, create, operationsByMethod);
        actors.add(definition);
        return definition;
    }

    /** The actor that a class or interface defines. */
    public ActorDefinition actor(Class<?> owner) {
        for (ActorDefinition actor : actors) {
            if (actor.owner == owner) {
                return actor;
            }
        }
        throw new IllegalArgumentException(
                owner.getName()
                        + (isEmpty()
                                ? " can't be found, nor any other definition. " + SETUP
                                : " is not marked @Actor"));
    }

    /** The operation that a method reference names. */
    public OperationDefinition operation(Serializable reference) {
        return find(reference, operationsByMethod, "@Operation");
    }

    public List<HandlerDefinition> queries() {
        return queries;
    }

    public List<HandlerDefinition> updates() {
        return updates;
    }

    public boolean isEmpty() {
        return workflows.isEmpty()
                && tasks.isEmpty()
                && actors.isEmpty()
                && queries.isEmpty()
                && updates.isEmpty();
    }

    @Override
    public void query(
            String name,
            Class<?> owner,
            String method,
            TypeOf<?> input,
            TypeOf<?> output,
            Definitions.WorkflowCode code) {
        var definition = new HandlerDefinition("query", name, owner, method, input, output, code);
        queries.add(definition);
        queriesByMethod.put(new MethodRefs.Method(owner.getName(), method), definition);
    }

    @Override
    public void update(
            String name,
            Class<?> owner,
            String method,
            TypeOf<?> input,
            TypeOf<?> output,
            Definitions.WorkflowCode code) {
        var definition = new HandlerDefinition("update", name, owner, method, input, output, code);
        updates.add(definition);
        updatesByMethod.put(new MethodRefs.Method(owner.getName(), method), definition);
    }

    @Override
    public WorkflowDefinition workflow(
            String name,
            Class<?> owner,
            String method,
            TypeOf<?> input,
            TypeOf<?> output,
            Definitions.WorkflowCode code) {
        var definition = new WorkflowDefinition(name, owner, method, input, output, code);
        workflows.add(definition);
        workflowsByMethod.put(new MethodRefs.Method(owner.getName(), method), definition);
        return definition;
    }

    @Override
    public TaskDefinition task(
            String name,
            Class<?> owner,
            String method,
            TypeOf<?> input,
            TypeOf<?> output,
            Definitions.TaskCode code) {
        var definition = new TaskDefinition(name, owner, method, input, output, code);
        tasks.add(definition);
        tasksByMethod.put(new MethodRefs.Method(owner.getName(), method), definition);
        return definition;
    }

    /** The task that a method reference names. */
    public TaskDefinition task(Serializable reference) {
        return find(reference, tasksByMethod, "@Task");
    }

    /** The workflow that a method reference names. */
    public WorkflowDefinition workflow(Serializable reference) {
        return find(reference, workflowsByMethod, "@Workflow");
    }

    /** The query that a method reference names. */
    public HandlerDefinition query(Serializable reference) {
        return find(reference, queriesByMethod, "@Query");
    }

    /** The update that a method reference names. */
    public HandlerDefinition update(Serializable reference) {
        return find(reference, updatesByMethod, "@Update");
    }

    private <D> D find(
            Serializable reference, Map<MethodRefs.Method, D> byMethod, String annotation) {
        MethodRefs.Method method = MethodRefs.of(reference);
        D found = byMethod.get(method);
        if (found == null) {
            found = inherited(reference, method, byMethod);
        }
        if (found == null) {
            throw new IllegalArgumentException(
                    method
                            + (isEmpty()
                                    ? " can't be found, nor any other task or workflow. " + SETUP
                                    : " is not marked " + annotation));
        }
        return found;
    }

    /** A reference can name a class that has the method from the one that defines it. */
    private static <D> D inherited(
            Serializable reference, MethodRefs.Method method, Map<MethodRefs.Method, D> byMethod) {
        Class<?> owner;
        try {
            owner = Class.forName(method.owner(), false, reference.getClass().getClassLoader());
        } catch (ClassNotFoundException e) {
            return null;
        }
        var above = new ArrayList<Class<?>>();
        above.add(owner);
        for (int i = 0; i < above.size(); i++) {
            Class<?> type = above.get(i);
            D found = byMethod.get(new MethodRefs.Method(type.getName(), method.name()));
            if (found != null) {
                return found;
            }
            if (type.getSuperclass() != null) {
                above.add(type.getSuperclass());
            }
            above.addAll(List.of(type.getInterfaces()));
        }
        return null;
    }
}
