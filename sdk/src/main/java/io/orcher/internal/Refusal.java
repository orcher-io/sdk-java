package io.orcher.internal;

import io.orcher.internal.proto.kernel.ProtocolError;
import io.orcher.internal.proto.kernel.ProtocolErrorKind;
import io.orcher.internal.proto.kernel.RunActivation;
import io.orcher.internal.proto.kernel.RunActivationResult;

/**
 * An activation that could not be processed. It never fails the run: sdk-core hands the run to
 * another worker, or sends it again whole.
 */
final class Refusal extends Exception {
    private static final long serialVersionUID = 1L;

    private final ProtocolErrorKind kind;

    Refusal(String message) {
        this(ProtocolErrorKind.PROTOCOL_ERROR_KIND_UNSPECIFIED, message);
    }

    Refusal(ProtocolErrorKind kind, String message) {
        super(message);
        this.kind = kind;
    }

    RunActivationResult answer(RunActivation activation) {
        return RunActivationResult.newBuilder()
                .setActivationId(activation.getActivationId())
                .setProtocolError(ProtocolError.newBuilder().setKind(kind).setMessage(getMessage()))
                .build();
    }
}
