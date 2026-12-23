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
    RESTARTED_FRESH;

    private static final String PREFIX = "WORKFLOW_STATUS_";

    static WorkflowStatus of(io.orcher.internal.proto.client.WorkflowStatus wire) {
        for (WorkflowStatus known : values()) {
            if (wire.name().equals(PREFIX + known.name())) {
                return known;
            }
        }
        return UNSPECIFIED;
    }

    io.orcher.internal.proto.client.WorkflowStatus wire() {
        return io.orcher.internal.proto.client.WorkflowStatus.valueOf(PREFIX + name());
    }
}
