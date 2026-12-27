package io.orcher;

import java.time.Duration;

/** How a session is held. */
public final class SessionOptions {
    private Duration creationTimeout = Duration.ofSeconds(30);
    private Duration executionTimeout = Duration.ofMinutes(10);

    private SessionOptions() {}

    public static SessionOptions defaults() {
        return new SessionOptions();
    }

    private SessionOptions copy() {
        var copy = new SessionOptions();
        copy.creationTimeout = creationTimeout;
        copy.executionTimeout = executionTimeout;
        return copy;
    }

    /** How long to wait for a worker with room for the session. The default is 30 seconds. */
    public SessionOptions creationTimeout(Duration timeout) {
        var copy = copy();
        copy.creationTimeout = Checks.aboveZero(timeout);
        return copy;
    }

    /**
     * How long the session may last. Its worker closes it then, even if its tasks still run. The
     * default is 10 minutes.
     */
    public SessionOptions executionTimeout(Duration timeout) {
        var copy = copy();
        copy.executionTimeout = Checks.aboveZero(timeout);
        return copy;
    }

    public Duration creationTimeout() {
        return creationTimeout;
    }

    public Duration executionTimeout() {
        return executionTimeout;
    }
}
