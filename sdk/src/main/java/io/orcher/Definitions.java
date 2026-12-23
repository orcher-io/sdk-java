package io.orcher;

import java.util.function.Supplier;

/**
 * The workflows and tasks of one class. The SDK's annotation processor writes the implementations,
 * and workers and clients find them with {@link java.util.ServiceLoader}. Programs don't use this
 * interface themselves.
 */
public interface Definitions {
    /** Adds the class's definitions. */
    void define(Registry registry);

    /** What definitions are added to. */
    interface Registry {
        /**
         * Adds a task.
         *
         * @param name what the engine knows it by
         * @param owner the class or interface with its method
         * @param method the method's name
         * @param input what it takes, or null for nothing
         * @param output what it returns, or null for nothing
         * @param code runs it, or null when another program does
         */
        TaskEntry task(
                String name,
                Class<?> owner,
                String method,
                TypeOf<?> input,
                TypeOf<?> output,
                TaskCode code);

        /** Adds a workflow, described as a task is. */
        WorkflowEntry workflow(
                String name,
                Class<?> owner,
                String method,
                TypeOf<?> input,
                TypeOf<?> output,
                WorkflowCode code);

        /**
         * Adds an actor.
         *
         * @param name what the engine knows it by
         * @param owner its class or interface
         * @param create makes the object its operations run on, or null when the program gives one
         */
        ActorEntry actor(String name, Class<?> owner, Supplier<?> create);

        /** Adds a query, described as a task is. */
        void query(
                String name,
                Class<?> owner,
                String method,
                TypeOf<?> input,
                TypeOf<?> output,
                WorkflowCode code);

        /** Adds an update, described as a task is. */
        void update(
                String name,
                Class<?> owner,
                String method,
                TypeOf<?> input,
                TypeOf<?> output,
                WorkflowCode code);
    }

    /** The options a task declares. */
    interface TaskEntry {
        /** The task's code is run on an object of its owner. */
        TaskEntry onInstance();

        TaskEntry retry(
                int maxAttempts,
                long initialIntervalMillis,
                long maxIntervalMillis,
                double backoffCoefficient,
                String... nonRetryableErrorTypes);

        TaskEntry timeout(long millis);

        TaskEntry heartbeatTimeout(long millis);

        TaskEntry priority(int priority);
    }

    /** The operations an actor declares. */
    interface ActorEntry {
        /** Adds an operation, described as a task is. */
        ActorEntry operation(
                String name,
                String method,
                boolean shared,
                TypeOf<?> input,
                TypeOf<?> output,
                OperationCode code);
    }

    /** The options a workflow declares: none so far. */
    interface WorkflowEntry {}

    /** Calls a task's method. */
    @FunctionalInterface
    interface TaskCode {
        Object run(Object instance, TaskContext ctx, Object input) throws Exception;
    }

    /** Calls an operation's method. */
    @FunctionalInterface
    interface OperationCode {
        Object run(Object actor, ActorContext ctx, Object input) throws Exception;
    }

    /** Calls the method of a workflow, or of what is asked of one. */
    @FunctionalInterface
    interface WorkflowCode {
        Object run(WorkflowContext ctx, Object input) throws Exception;
    }
}
