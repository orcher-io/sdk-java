package io.orcher.internal;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.ClientException;
import io.orcher.ErrorCode;
import io.orcher.OrcherException;
import io.orcher.UpdateFailedException;
import io.orcher.UpdateRejectedException;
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
            case UPDATE_REJECTED ->
                    new UpdateRejectedException(
                            error.getMessage(), error.getErrorType(), workflowId, error.getRunId());
            case UPDATE_FAILED ->
                    new UpdateFailedException(
                            error.getMessage(), error.getErrorType(), workflowId, error.getRunId());
            default -> new ClientException(code, error.getMessage(), error.getRetryable());
        };
    }

    /** A call of the core. */
    @FunctionalInterface
    interface Ask<T> {
        T ask() throws CoreException, InterruptedException, InvalidProtocolBufferException;
    }

    /** Makes a call for a task or an operation, which can let its failure pass. */
    static <T> T asking(Ask<T> call) {
        try {
            return call.ask();
        } catch (CoreException e) {
            throw of(e);
        } catch (InterruptedException e) {
            throw interrupted();
        } catch (InvalidProtocolBufferException e) {
            throw new OrcherException("the engine's answer can't be read", e);
        }
    }

    public static ClientException interrupted() {
        Thread.currentThread().interrupt();
        return new ClientException(
                ErrorCode.INTERRUPTED, "the thread was interrupted while it waited", false);
    }
}
