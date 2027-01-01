package io.orcher;

/**
 * What a client gets when a workflow's handler failed on an update. What it changed before it
 * failed may stand. {@link UpdateRejectedException} is one that changed nothing.
 */
public class UpdateFailedException extends WorkflowException {
    private static final long serialVersionUID = 1L;

    private final String errorType;

    public UpdateFailedException(String reason, String errorType, String workflowId, String runId) {
        this(ErrorCode.UPDATE_FAILED, "an update failed", reason, errorType, workflowId, runId);
    }

    UpdateFailedException(
            ErrorCode code,
            String what,
            String reason,
            String errorType,
            String workflowId,
            String runId) {
        super(code, what, reason, workflowId, runId);
        this.errorType = errorType;
    }

    /** The type of the {@link ApplicationException} the handler threw, or empty for another. */
    public String errorType() {
        return errorType;
    }
}
