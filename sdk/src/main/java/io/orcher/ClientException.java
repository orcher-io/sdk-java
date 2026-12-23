package io.orcher;

/**
 * A client's call that failed. One about a workflow that does not exist, or that ended without a
 * result, is a {@link WorkflowException}.
 */
public class ClientException extends OrcherException {
    private static final long serialVersionUID = 1L;

    private final ErrorCode code;
    private final boolean retryable;

    public ClientException(ErrorCode code, String message, boolean retryable) {
        super(message);
        this.code = code;
        this.retryable = retryable;
    }

    public ErrorCode code() {
        return code;
    }

    /** Whether the call could succeed if made again. */
    public boolean isRetryable() {
        return retryable;
    }
}
