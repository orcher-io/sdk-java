package io.orcher;

/** Where a run of a workflow is. */
public enum WorkflowStatus {
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
    TERMINATED,
    TIMED_OUT,
    /** The run ended by restarting itself as a fresh run of the same workflow. */
    RESTARTED_FRESH,
    /** The run was reset. It has ended, and the workflow goes on in a new run. */
    RESET,
    /** No worker has taken the run yet. */
    PENDING,
    /**
     * A status that this version of the SDK does not know, which a newer engine can send. It says
     * neither that the run has ended nor that it still runs. A list of only such runs is empty.
     */
    UNKNOWN;

    private static final String PREFIX = "WORKFLOW_STATUS_";

    static WorkflowStatus of(io.orcher.internal.proto.client.WorkflowStatus wire) {
        for (WorkflowStatus known : values()) {
            if (wire.name().equals(PREFIX + known.name())) {
                return known;
            }
        }
        return UNKNOWN;
    }

    io.orcher.internal.proto.client.WorkflowStatus wire() {
        return io.orcher.internal.proto.client.WorkflowStatus.valueOf(PREFIX + name());
    }
}
