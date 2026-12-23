package io.orcher;

/**
 * What a workflow gets from a task that failed for good: its retries are used up, or its failure
 * allows none.
 */
public class TaskFailedException extends OrcherException {
    private static final long serialVersionUID = 1L;

    private final String taskType;
    private final int attempts;
    private final String reason;
    private final String errorType;
    private final FailureCode code;

    public TaskFailedException(
            String taskType, int attempts, String reason, String errorType, FailureCode code) {
        super("task \"" + taskType + "\" failed after " + attempts + " attempts: " + reason);
        this.taskType = taskType;
        this.attempts = attempts;
        this.reason = reason;
        this.errorType = errorType;
        this.code = code;
    }

    public String taskType() {
        return taskType;
    }

    /** How many times the task ran. */
    public int attempts() {
        return attempts;
    }

    /** The message of what the task threw. */
    public String reason() {
        return reason;
    }

    /**
     * The type of the {@link ApplicationException} the task threw, or empty if it threw another.
     */
    public String errorType() {
        return errorType;
    }

    public FailureCode code() {
        return code;
    }
}
