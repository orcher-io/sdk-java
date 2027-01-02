package io.orcher;

import java.time.Duration;
import java.time.Instant;

/** A clock that a replay repeats. */
public interface WorkflowTime {
    /**
     * When the last thing the workflow waited for happened, or when the workflow started. It does
     * not move while the code runs.
     */
    Instant now();

    /**
     * When this run of the workflow started. Unlike {@link #now}, it never moves. A run that {@link
     * WorkflowContext#restartFresh} began has a start of its own.
     */
    Instant startedAt();

    /**
     * The time from {@link #startedAt} to {@link #now}, so it is the same at this point of the code
     * in every replay:
     *
     * <pre>{@code
     * if (ctx.time().elapsed().compareTo(Duration.ofDays(2)) > 0) {
     *     ctx.executeTask(Orders::escalate, order).await();
     * }
     * }</pre>
     */
    default Duration elapsed() {
        return Duration.between(startedAt(), now());
    }
}
