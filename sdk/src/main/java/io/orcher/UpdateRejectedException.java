package io.orcher;

/**
 * What a client gets when a workflow refused an update before applying it, such as one it has no
 * handler for. It changed nothing. An engine that doesn't tell a refusal apart has the client throw
 * {@link UpdateFailedException} for these too, so catch that one unless the difference matters.
 */
public class UpdateRejectedException extends UpdateFailedException {
    private static final long serialVersionUID = 1L;

    public UpdateRejectedException(
            String reason, String errorType, String workflowId, String runId) {
        super(
                ErrorCode.UPDATE_REJECTED,
                "an update was rejected",
                reason,
                errorType,
                workflowId,
                runId);
    }
}
