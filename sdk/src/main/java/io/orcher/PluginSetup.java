package io.orcher;

import io.orcher.internal.Registry;
import io.orcher.internal.Registry.TaskDefinition;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Where a {@link Plugin} adds what it has to a worker. */
@SuppressWarnings("overloads") // only a lambda is ambiguous, and those are refused
public final class PluginSetup {
    /** The code of a task with an input and a result. */
    @FunctionalInterface
    public interface Function<I, O> {
        O run(TaskContext ctx, I input) throws Exception;
    }

    /** The code of a task with an input. */
    @FunctionalInterface
    public interface Action<I> {
        void run(TaskContext ctx, I input) throws Exception;
    }

    /** The code of a task with a result. */
    @FunctionalInterface
    public interface NoInputFunction<O> {
        O run(TaskContext ctx) throws Exception;
    }

    /** The code of a task with neither. */
    @FunctionalInterface
    public interface NoInputAction {
        void run(TaskContext ctx) throws Exception;
    }

    /**
     * The defaults of a plugin's task, for when a workflow on this worker calls it. They take the
     * place of those its {@link Task} gives, and those chained onto the call take theirs.
     */
    public static final class TaskOptions {
        private final TaskDefinition definition;

        private TaskOptions(TaskDefinition definition) {
            this.definition = definition;
        }

        /** How long one attempt may take. */
        public TaskOptions timeout(Duration timeout) {
            definition.timeout(Checks.aboveZero(timeout).toMillis());
            return this;
        }

        /** How long an attempt may go without a heartbeat. */
        public TaskOptions heartbeatTimeout(Duration timeout) {
            definition.heartbeatTimeout(Checks.aboveZero(timeout).toMillis());
            return this;
        }

        /** How an attempt that failed is tried again. */
        public TaskOptions retryPolicy(RetryPolicy policy) {
            definition.retry(policy);
            return this;
        }

        /** Tasks with a higher one are handed out first. */
        public TaskOptions priority(int priority) {
            definition.priority(Checks.atLeast("priority", priority, 0));
            return this;
        }
    }

    private final Registry registry;
    final List<TaskDefinition> tasks = new ArrayList<>();
    final List<Interceptor> interceptors = new ArrayList<>();

    PluginSetup(Registry registry) {
        this.registry = registry;
    }

    /** Has the worker run a task with {@code code}. */
    public <T, I, O> TaskOptions task(TaskRef.Method<T, I, O> task, Function<I, O> code) {
        return add(task, (instance, ctx, input) -> code.run(ctx, input(input)));
    }

    /** Has the worker run a task that returns nothing with {@code code}. */
    public <T, I> TaskOptions task(TaskRef.ActionMethod<T, I> task, Action<I> code) {
        return add(
                task,
                (instance, ctx, input) -> {
                    code.run(ctx, input(input));
                    return null;
                });
    }

    /** Has the worker run a task that takes nothing with {@code code}. */
    public <T, O> TaskOptions task(TaskRef.NoInputMethod<T, O> task, NoInputFunction<O> code) {
        return add(task, (instance, ctx, input) -> code.run(ctx));
    }

    /** Has the worker run a task that takes and returns nothing with {@code code}. */
    public <T> TaskOptions task(TaskRef.NoInputActionMethod<T> task, NoInputAction code) {
        return add(
                task,
                (instance, ctx, input) -> {
                    code.run(ctx);
                    return null;
                });
    }

    @SuppressWarnings("unchecked") // it was read as the type the task takes
    private static <I> I input(Object input) {
        return (I) input;
    }

    private TaskOptions add(TaskRef task, Definitions.TaskCode code) {
        TaskDefinition declared = registry.task(task);
        if (declared.runsHere()) {
            throw new IllegalArgumentException(
                    "task \""
                            + declared.name
                            + "\" has code of its own; a plugin's tasks are declared in an"
                            + " interface");
        }
        TaskDefinition definition = declared.with(code);
        tasks.add(definition);
        return new TaskOptions(definition);
    }

    /** Wraps everything the worker runs, as {@link Worker.Builder#interceptor} does. */
    public void interceptor(Interceptor interceptor) {
        interceptors.add(interceptor);
    }
}
