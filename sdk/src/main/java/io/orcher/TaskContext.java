package io.orcher;

import java.time.Duration;

/**
 * What a task learns about its attempt, and reports.
 *
 * <p>The task's thread is interrupted when the task should stop: when the engine asks it to cancel,
 * when the attempt runs out of time, or when the worker is stopping and its grace time is over.
 * Blocking calls then end by themselves. Code that computes without blocking calls {@link
 * #heartbeat} now and then, which throws once the task should stop.
 *
 * <p>The context can be used from other threads for as long as the task runs. The SDK implements
 * it; a later version may add methods.
 */
public interface TaskContext {
    /** The id of the workflow that called the task. */
    String workflowId();

    /** The id of the run that called the task. */
    String runId();

    /**
     * The task's id in its workflow run. It is the same for every attempt, so with {@link #runId}
     * it makes an idempotency key.
     */
    String taskId();

    /** The name the task is defined under. */
    String taskType();

    /** Which attempt this is, from 1. */
    int attempt();

    /** Whether an earlier attempt failed. */
    default boolean isRetry() {
        return attempt() > 1;
    }

    /** Whether the engine asked the task to stop. */
    boolean isCancelled();

    /**
     * How long the task may go without a heartbeat from its code, or zero when it need not
     * heartbeat.
     */
    Duration heartbeatTimeout();

    /**
     * Tells the engine that the task is alive.
     *
     * @throws TaskCanceledException once the task should stop
     */
    void heartbeat();

    /** {@link #heartbeat} with progress for people to see. */
    void heartbeat(Object details);

    /**
     * Records the tokens one call to a model took and gave. Why it stopped and what it cost are
     * chained on:
     *
     * <pre>{@code
     * ctx.recordUsage(120, 40).finishReason("stop").cost(0.0041, "USD");
     * }</pre>
     *
     * <p>A task that calls a model several times records each, and they add up.
     */
    UsageRecord recordUsage(long inputTokens, long outputTokens);

    /**
     * Reports how many tokens the task used against the rate limit it was called with, which
     * corrects the cost it was expected to use.
     */
    void recordRateLimitUse(long used);

    /**
     * A stream of the workflow run, to write to as the task goes, such as a model's tokens. Clients
     * read it with {@link WorkflowHandle#stream}.
     */
    StreamWriter stream(String name);
}
