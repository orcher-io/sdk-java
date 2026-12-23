package io.orcher;

import java.time.Duration;
import java.util.List;

/**
 * How a failed task or workflow is retried.
 *
 * <pre>{@code
 * RetryPolicy.maxAttempts(5).initialInterval(Duration.ofMillis(200))
 * }</pre>
 */
public final class RetryPolicy {
    /** As the number of attempts, retries without a limit. */
    public static final int UNLIMITED = -1;

    private final int attempts;
    private final Duration initialInterval;
    private final Duration maxInterval;
    private final double backoffCoefficient;
    private final List<String> nonRetryableErrorTypes;

    private RetryPolicy(
            int attempts,
            Duration initialInterval,
            Duration maxInterval,
            double backoffCoefficient,
            List<String> nonRetryableErrorTypes) {
        if (attempts < 1 && attempts != UNLIMITED) {
            throw new IllegalArgumentException(
                    "the number of attempts must be at least 1 or UNLIMITED, got " + attempts);
        }
        if (initialInterval.isNegative() || maxInterval.isNegative()) {
            throw new IllegalArgumentException("a retry's wait must not be negative");
        }
        if (!(backoffCoefficient >= 1) || Double.isInfinite(backoffCoefficient)) {
            throw new IllegalArgumentException(
                    "the backoff coefficient must be at least 1, got " + backoffCoefficient);
        }
        this.attempts = attempts;
        this.initialInterval = initialInterval;
        this.maxInterval = maxInterval;
        this.backoffCoefficient = backoffCoefficient;
        this.nonRetryableErrorTypes = List.copyOf(nonRetryableErrorTypes);
    }

    /** Three attempts, with waits from one second up to one minute, each twice the last. */
    public static RetryPolicy defaults() {
        return maxAttempts(3);
    }

    /** At most that many attempts, the first included, with the default waits. */
    public static RetryPolicy maxAttempts(int attempts) {
        return new RetryPolicy(
                attempts, Duration.ofSeconds(1), Duration.ofMinutes(1), 2, List.of());
    }

    /** The wait before the first retry. */
    public RetryPolicy initialInterval(Duration interval) {
        return new RetryPolicy(
                attempts, interval, maxInterval, backoffCoefficient, nonRetryableErrorTypes);
    }

    /** The longest wait between retries. */
    public RetryPolicy maxInterval(Duration interval) {
        return new RetryPolicy(
                attempts, initialInterval, interval, backoffCoefficient, nonRetryableErrorTypes);
    }

    /** Multiplies the wait after each retry. */
    public RetryPolicy backoffCoefficient(double coefficient) {
        return new RetryPolicy(
                attempts, initialInterval, maxInterval, coefficient, nonRetryableErrorTypes);
    }

    /** The types of {@link ApplicationException} that are never retried. */
    public RetryPolicy nonRetryableErrorTypes(String... types) {
        return new RetryPolicy(
                attempts, initialInterval, maxInterval, backoffCoefficient, List.of(types));
    }

    public int maxAttempts() {
        return attempts;
    }

    public Duration initialInterval() {
        return initialInterval;
    }

    public Duration maxInterval() {
        return maxInterval;
    }

    public double backoffCoefficient() {
        return backoffCoefficient;
    }

    public List<String> nonRetryableErrorTypes() {
        return nonRetryableErrorTypes;
    }
}
