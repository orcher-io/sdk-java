package io.orcher;

/** What a workflow gets from a child workflow that ended without a result. */
public class ChildWorkflowFailedException extends OrcherException {
    private static final long serialVersionUID = 1L;

    private final String workflowType;
    private final String workflowId;
    private final String reason;
    private final FailureCode code;

    public ChildWorkflowFailedException(
            String workflowType, String workflowId, String reason, FailureCode code) {
        super("child workflow \"" + workflowType + "\" (" + workflowId + ") failed: " + reason);
        this.workflowType = workflowType;
        this.workflowId = workflowId;
        this.reason = reason;
        this.code = code;
    }

    public String workflowType() {
        return workflowType;
    }

    public String workflowId() {
        return workflowId;
    }

    /** The message of what the child threw, or how it ended. */
    public String reason() {
        return reason;
    }

    public FailureCode code() {
        return code;
    }
}
