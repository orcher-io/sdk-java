package io.orcher;

/** What starting a workflow does when its id has been used. */
public enum WorkflowIdReusePolicy {
    /** Starts a new run once the earlier one has ended. */
    ALLOW_DUPLICATE,
    /** Starts a new run only when the earlier one did not complete. */
    ALLOW_DUPLICATE_FAILED_ONLY,
    /** Never uses an id twice. */
    REJECT_DUPLICATE,
    /** Ends the earlier run if it is still running. */
    TERMINATE_IF_RUNNING
}
