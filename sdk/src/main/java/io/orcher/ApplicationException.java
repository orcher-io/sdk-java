package io.orcher;

/**
 * A failure a task or workflow names itself, so that a retry policy can list it and the code that
 * catches it can tell it apart.
 */
public class ApplicationException extends OrcherException {
    private static final long serialVersionUID = 1L;

    private final String errorType;
    private final boolean nonRetryable;

    /**
     * A failure of a type that {@link RetryPolicy#nonRetryableErrorTypes} can name.
     *
     * @param errorType the type
     */
    public ApplicationException(String errorType, String message) {
        this(errorType, message, false, null);
    }

    protected ApplicationException(
            String errorType, String message, boolean nonRetryable, Throwable cause) {
        super(message, cause);
        this.errorType = errorType;
        this.nonRetryable = nonRetryable;
    }

    /** A failure that is never retried, whatever the retry policy says. */
    public static ApplicationException nonRetryable(String errorType, String message) {
        return new ApplicationException(errorType, message, true, null);
    }

    /** {@link #nonRetryable(String, String)} with what caused it. */
    public static ApplicationException nonRetryable(
            String errorType, String message, Throwable cause) {
        return new ApplicationException(errorType, message, true, cause);
    }

    public String errorType() {
        return errorType;
    }

    /** Whether no retry can succeed. */
    public boolean isNonRetryable() {
        return nonRetryable;
    }
}
