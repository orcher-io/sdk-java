package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.ApplicationException;
import io.orcher.Definitions;
import io.orcher.OrcherException;
import io.orcher.RetryPolicy;
import io.orcher.TypeOf;
import io.orcher.internal.proto.kernel.Payload;
import java.io.Serializable;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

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

        public final Type output() {
            return output;
        }

        /** What a definition's code does with its input. */
        @FunctionalInterface
        interface Body {
            Object run(Object input) throws Exception;
        }

        /** Runs {@code body} on an input as the protocol carries it, and returns what it did so. */
        final ByteString invoke(Codec codec, List<Payload> given, Body body) throws Exception {
            String what =
                    (this instanceof TaskDefinition ? "task \"" : "workflow \"") + name + "\"";
            Object value;
            try {
                value = codec.decode(Codec.first(given), input, "the input of " + what);
            } catch (OrcherException e) {
                // Another attempt would be given the same.
                throw ApplicationException.nonRetryable("InvalidInput", e.getMessage(), e);
            }
            Object result = body.run(value);
            try {
                return codec.encode(result, "the result of " + what);
            } catch (OrcherException e) {
                throw ApplicationException.nonRetryable("InvalidResult", e.getMessage(), e);
            }
        }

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
        public boolean runsHere() {
            return code != null;
        }
    }

    public static final class TaskDefinition extends Definition implements Definitions.TaskEntry {
        final Definitions.TaskCode code;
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
            this.code = code;
        }

        @Override
        public boolean runsHere() {
            return code != null;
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

    public boolean isEmpty() {
        return workflows.isEmpty() && tasks.isEmpty();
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
    TaskDefinition task(Serializable reference) {
        return find(reference, tasksByMethod, "@Task");
    }

    /** The workflow that a method reference names. */
    public WorkflowDefinition workflow(Serializable reference) {
        return find(reference, workflowsByMethod, "@Workflow");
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
