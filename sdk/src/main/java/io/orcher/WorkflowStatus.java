package io.orcher;

/** Where a workflow is. */
public enum WorkflowStatus {
    /** The engine gave a status this version of the SDK does not know. */
    UNSPECIFIED,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
    TERMINATED,
    TIMED_OUT,
    RESTARTED_FRESH
}
