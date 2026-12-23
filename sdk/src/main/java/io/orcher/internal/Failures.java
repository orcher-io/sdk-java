package io.orcher.internal;

import io.orcher.ApplicationException;
import io.orcher.FailureCode;
import io.orcher.internal.proto.kernel.End;
import io.orcher.internal.proto.kernel.Failure;

/** Failures as the protocol carries them. */
public final class Failures {
    private Failures() {}

    /** The first {@code type} among a failure and what caused it, or null. */
    static <T extends Throwable> T find(Throwable failure, Class<T> type) {
        Throwable at = failure;
        // A cause can lead back to what it caused.
        for (int depth = 0; at != null && depth < 100; depth++) {
            if (type.isInstance(at)) {
                return type.cast(at);
            }
            at = at.getCause();
        }
        return null;
    }

    public static Failure.Builder of(Throwable thrown) {
        String message = thrown.getMessage();
        var failure =
                Failure.newBuilder()
                        // Many of Java's own say little without their name.
                        .setMessage(
                                message == null || message.isBlank() ? thrown.toString() : message)
                        .setCode(
                                io.orcher.internal.proto.kernel.FailureCode
                                        .FAILURE_CODE_APPLICATION);
        var application = find(thrown, ApplicationException.class);
        if (application != null) {
            failure.setErrorType(application.errorType())
                    .setNonRetryable(application.isNonRetryable());
        }
        return failure;
    }

    /** Why a step failed, taken from how it ended when its failure doesn't say. */
    static FailureCode code(Failure failure, End end) {
        return switch (failure.getCode()) {
            case FAILURE_CODE_APPLICATION -> FailureCode.APPLICATION;
            case FAILURE_CODE_TIMED_OUT -> FailureCode.TIMED_OUT;
            case FAILURE_CODE_CANCELLED -> FailureCode.CANCELLED;
            case FAILURE_CODE_TERMINATED -> FailureCode.TERMINATED;
            case FAILURE_CODE_NON_DETERMINISM -> FailureCode.NON_DETERMINISM;
            case FAILURE_CODE_PAYLOAD_TOO_LARGE -> FailureCode.PAYLOAD_TOO_LARGE;
            case FAILURE_CODE_INVALID_COMMAND -> FailureCode.INVALID_COMMAND;
            case UNRECOGNIZED -> FailureCode.UNSPECIFIED;
            case FAILURE_CODE_UNSPECIFIED ->
                    switch (end) {
                        case END_CANCELLED -> FailureCode.CANCELLED;
                        case END_TIMED_OUT -> FailureCode.TIMED_OUT;
                        case END_TERMINATED -> FailureCode.TERMINATED;
                        default -> FailureCode.UNSPECIFIED;
                    };
        };
    }
}
