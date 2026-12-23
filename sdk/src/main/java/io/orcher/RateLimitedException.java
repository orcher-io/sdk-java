package io.orcher;

import java.time.Duration;

/**
 * Says that a provider refused a task's call over its rate limit. The task runs again after the
 * wait, and the attempt is not counted.
 */
public class RateLimitedException extends OrcherException {
    private static final long serialVersionUID = 1L;

    private final Duration retryAfter;

    /**
     * @param retryAfter how long the provider asked to wait
     */
    public RateLimitedException(Duration retryAfter, String message) {
        super("rate limited by the provider, retry after " + retryAfter + ": " + message);
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
