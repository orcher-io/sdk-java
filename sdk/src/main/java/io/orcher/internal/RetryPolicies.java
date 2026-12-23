package io.orcher.internal;

import io.orcher.RetryPolicy;

/** Retry policies as the protocol carries them. */
public final class RetryPolicies {
    private RetryPolicies() {}

    public static io.orcher.internal.proto.kernel.RetryPolicy.Builder of(RetryPolicy policy) {
        return io.orcher.internal.proto.kernel.RetryPolicy.newBuilder()
                .setMaxAttempts(Math.max(policy.maxAttempts(), 0)) // 0 is no limit
                .setFirstDelay(Times.of(policy.initialInterval()))
                .setMaxDelay(Times.of(policy.maxInterval()))
                .setDelayMultiplier(policy.backoffCoefficient())
                .addAllNeverRetryTypes(policy.nonRetryableErrorTypes());
    }
}
