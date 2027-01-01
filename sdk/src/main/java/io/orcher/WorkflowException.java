package io.orcher;

/**
 * What a client gets about a workflow: it failed, was cancelled, was terminated or timed out, or it
 * does not exist, or its id is taken. {@link #code} says which.
 */
public class WorkflowException extends ClientException {
    private static final long serialVersionUID = 1L;

    private final String workflowId;
    private final String runId;
    private final String reason;

    public WorkflowException(ErrorCode code, String reason, String workflowId, String runId) {
        this(code, "", reason, workflowId, runId);
    }

    /** One that says {@code what} happened, before the reason. */
    WorkflowException(ErrorCode code, String what, String reason, String workflowId, String runId) {
        super(
                code,
                "workflow \"" + workflowId + "\": " + (what.isEmpty() ? "" : what + ": ") + reason,
                false);
        this.workflowId = workflowId;
        this.runId = runId;
        this.reason = reason;
    }

    public String workflowId() {
        return workflowId;
    }

    /**
     * The run this is about, or empty when there is none. For {@link
     * ErrorCode#WORKFLOW_ALREADY_EXISTS} it is the run holding the id.
     */
    public String runId() {
        return runId;
    }

    /** What the engine said, such as the message of what the workflow threw. */
    public String reason() {
        return reason;
    }
}
