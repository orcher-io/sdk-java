package io.orcher;

import java.time.Instant;

/** A clock that a replay repeats. */
public interface WorkflowTime {
    /**
     * When the last thing the workflow waited for happened, or when the workflow started. It does
     * not move while the code runs.
     */
    Instant now();
}
