package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.orcher.ErrorCode;
import io.orcher.UpdateFailedException;
import io.orcher.UpdateRejectedException;
import io.orcher.internal.proto.client.ClientError;
import org.junit.jupiter.api.Test;

class ErrorsTest {
    private static UpdateFailedException update(io.orcher.internal.proto.client.ErrorCode code) {
        return (UpdateFailedException)
                Errors.of(
                        ClientError.newBuilder()
                                .setCode(code)
                                .setMessage("no stock")
                                .setErrorType("OutOfStock")
                                .build(),
                        "order-1");
    }

    @Test
    void aRefusedUpdateIsAKindOfFailedOne() {
        var failed = update(io.orcher.internal.proto.client.ErrorCode.ERROR_CODE_UPDATE_FAILED);
        assertEquals(UpdateFailedException.class, failed.getClass());
        assertEquals(ErrorCode.UPDATE_FAILED, failed.code());
        assertEquals("workflow \"order-1\": an update failed: no stock", failed.getMessage());
        assertEquals("no stock", failed.reason());
        assertEquals("OutOfStock", failed.errorType());

        var refused = update(io.orcher.internal.proto.client.ErrorCode.ERROR_CODE_UPDATE_REJECTED);
        assertEquals(UpdateRejectedException.class, refused.getClass());
        assertEquals(ErrorCode.UPDATE_REJECTED, refused.code());
        assertEquals(
                "workflow \"order-1\": an update was rejected: no stock", refused.getMessage());
        assertEquals("OutOfStock", refused.errorType());
    }
}
