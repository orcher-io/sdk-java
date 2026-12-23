package io.orcher;

/**
 * What {@link WorkflowContext#execute} throws when its step failed. The failure is recorded, so a
 * replay throws the same.
 */
public class StepFailedException extends OrcherException {
    private static final long serialVersionUID = 1L;

    private final String stepName;
    private final String reason;
    private final String errorType;

    public StepFailedException(String stepName, String reason, String errorType) {
        super("step \"" + stepName + "\" failed: " + reason);
        this.stepName = stepName;
        this.reason = reason;
        this.errorType = errorType;
    }

    public String stepName() {
        return stepName;
    }

    /** The message of what the step threw. */
    public String reason() {
        return reason;
    }

    /** The type of the {@link ApplicationException} it threw, or empty if it threw another. */
    public String errorType() {
        return errorType;
    }
}
