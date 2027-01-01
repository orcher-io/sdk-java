package io.orcher;

/**
 * Wraps what a worker runs, for what concerns all of it, such as tracing or access checks. Give it
 * to a worker with {@link Worker.Builder#interceptor}.
 *
 * <p>Each method is given the input and calls {@code next} to go on, with the same context or one
 * that wraps it. It returns what {@code next} did, or something else in its place. One that is not
 * overridden wraps nothing.
 *
 * <pre>{@code
 * class Timing implements Interceptor {
 *     public Object task(TaskContext ctx, Object input, Next<TaskContext> next) throws Exception {
 *         long start = System.nanoTime();
 *         try {
 *             return next.proceed(ctx, input);
 *         } finally {
 *             timer.record(ctx.taskType(), System.nanoTime() - start);
 *         }
 *     }
 * }
 * }</pre>
 *
 * <p>An input is of the type its definition takes and a result of the type it returns, and null
 * where there is none; any other is refused. One interceptor serves everything the worker runs at
 * the same time, so it must allow that.
 */
public interface Interceptor {
    /**
     * Goes on to the next interceptor, or to the code.
     *
     * @param <C> the context of what runs
     */
    @FunctionalInterface
    interface Next<C> {
        Object proceed(C ctx, Object input) throws Exception;
    }

    /**
     * Wraps a workflow's code. It runs again on every replay, so it must be as deterministic as the
     * workflow itself. Use {@link WorkflowContext#isReplaying} to log or count something once, at
     * the start as well as at the end: {@code next} also ends each time the worker puts a waiting
     * run aside.
     */
    default Object workflow(WorkflowContext ctx, Object input, Next<WorkflowContext> next)
            throws Exception {
        return next.proceed(ctx, input);
    }

    /** Wraps each attempt of a task. */
    default Object task(TaskContext ctx, Object input, Next<TaskContext> next) throws Exception {
        return next.proceed(ctx, input);
    }

    /**
     * Wraps each operation on an actor. {@code ctx} only reads the actor's state, also around an
     * operation that changes it, and is passed on as it is.
     */
    default Object operation(SharedActorContext ctx, Object input, Next<SharedActorContext> next)
            throws Exception {
        return next.proceed(ctx, input);
    }
}
