package io.orcher;

import java.util.List;

/**
 * Says that a saga could not undo all of its steps. The exceptions it holds are suppressed ones and
 * not its cause: something was left half done, which is not to be taken for either of them.
 */
public class SagaCompensationException extends OrcherException {
    private static final long serialVersionUID = 1L;

    private final transient List<String> failed;
    private final Exception reason;
    private final Exception stepFailure;

    SagaCompensationException(List<String> failed, Exception reason, Exception stepFailure) {
        super(message(failed, reason, stepFailure));
        this.failed = List.copyOf(failed);
        this.reason = reason;
        this.stepFailure = stepFailure;
        addSuppressed(reason);
        if (stepFailure != null) {
            addSuppressed(stepFailure);
        }
    }

    private static String message(List<String> failed, Exception reason, Exception stepFailure) {
        String first = "\"" + failed.get(0) + "\"";
        return "saga: "
                + (failed.size() == 1
                        ? "compensation " + first + " failed: "
                        : failed.size()
                                + " compensations failed, the first of them "
                                + first
                                + ": ")
                + text(reason)
                + (stepFailure == null
                        ? ""
                        : "; they ran because a step failed: " + text(stepFailure));
    }

    private static String text(Exception e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    /** The names of the compensations that failed, in the order they ran. */
    public List<String> failed() {
        return failed;
    }

    /** What the first of them threw. */
    public Exception reason() {
        return reason;
    }

    /**
     * What the step threw that made the saga compensate, or null when the workflow called {@link
     * Saga#compensate}.
     */
    public Exception stepFailure() {
        return stepFailure;
    }
}
