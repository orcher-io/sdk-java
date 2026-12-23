package io.orcher.internal;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.ClientException;
import io.orcher.ErrorCode;
import io.orcher.WorkflowException;
import io.orcher.internal.proto.client.ClientError;

/** The core library's errors as this SDK's exceptions. */
public final class Errors {
    private Errors() {}

    public static ClientException of(CoreException refused) {
        try {
            var thrown = of(ClientError.parseFrom(refused.encoded()), "");
            thrown.initCause(refused);
            return thrown;
        } catch (InvalidProtocolBufferException e) {
            var thrown = new ClientException(ErrorCode.UNKNOWN, refused.getMessage(), false);
            thrown.initCause(refused);
            return thrown;
        }
    }

    /**
     * @param workflowId the workflow the call was about, or empty for none
     */
    public static ClientException of(ClientError error, String workflowId) {
        ErrorCode code = ErrorCode.UNKNOWN;
        for (ErrorCode known : ErrorCode.values()) {
            if (error.getCode().name().equals("ERROR_CODE_" + known.name())) {
                code = known;
            }
        }
        return switch (code) {
            case WORKFLOW_NOT_FOUND,
                    WORKFLOW_ALREADY_EXISTS,
                    WORKFLOW_EXECUTION_FAILED,
                    WORKFLOW_CANCELED,
                    WORKFLOW_TERMINATED,
                    WORKFLOW_TIMEOUT ->
                    new WorkflowException(code, error.getMessage(), workflowId, error.getRunId());
            default -> new ClientException(code, error.getMessage(), error.getRetryable());
        };
    }

    public static ClientException interrupted() {
        Thread.currentThread().interrupt();
        return new ClientException(
                ErrorCode.INTERRUPTED, "the thread was interrupted while it waited", false);
    }
}
