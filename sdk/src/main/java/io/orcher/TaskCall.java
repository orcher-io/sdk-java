package io.orcher;

import java.time.Duration;

/**
 * A task that a workflow called. Options are chained on it, and {@link #await} waits for its
 * result:
 *
 * <pre>{@code
 * String receipt = ctx.executeTask(Orders::charge, order).priority(5).await();
 * }</pre>
 *
 * <p>Tasks called before the first {@code await} run at the same time. The options are fixed once
 * the workflow next waits, or runs a step with {@link WorkflowContext#execute}.
 *
 * @param <O> what the task returns
 */
public interface TaskCall<O> {
    /**
     * Counts the task against the provider rate limit named {@code key}, such as {@code
     * "openai/gpt-4o"}.
     *
     * @param cost how many tokens the task is expected to use, or 0 when that is not known. The
     *     task reports what it did use with {@link TaskContext#recordRateLimitUse}.
     */
    TaskCall<O> rateLimit(String key, long cost);

    /** Runs the task before waiting tasks of a lower priority. */
    TaskCall<O> priority(int priority);

    /** How long one attempt may run. */
    TaskCall<O> timeout(Duration timeout);

    /** How long an attempt may go without a heartbeat from its code. */
    TaskCall<O> heartbeatTimeout(Duration timeout);

    /**
     * How long the task may wait for a worker to start it. By default it waits as long as it takes.
     */
    TaskCall<O> queueTimeout(Duration timeout);

    /** How the task is retried. */
    TaskCall<O> retryPolicy(RetryPolicy policy);

    /** Sends a value with the task, beside its input. */
    TaskCall<O> header(String name, Object value);

    /**
     * Waits for the task's result.
     *
     * @throws TaskFailedException when the task failed for good
     * @throws WorkflowCanceledException when the workflow learns here that it was asked to cancel
     */
    O await();
}
