package io.orcher;

import java.time.Duration;

/** How a session is held. */
public final class SessionOptions {
    private Duration creationTimeout = Duration.ofSeconds(30);
    private Duration executionTimeout = Duration.ofMinutes(10);
    private int maxConcurrentTasks = 1;
    private Duration heartbeatInterval = Duration.ofSeconds(5);

    private SessionOptions() {}

    public static SessionOptions defaults() {
        return new SessionOptions();
    }

    private SessionOptions copy() {
        var copy = new SessionOptions();
        copy.creationTimeout = creationTimeout;
        copy.executionTimeout = executionTimeout;
        copy.maxConcurrentTasks = maxConcurrentTasks;
        copy.heartbeatInterval = heartbeatInterval;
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

    /** How many of the session's tasks may run at once. The default is 1. */
    public SessionOptions maxConcurrentTasks(int n) {
        var copy = copy();
        copy.maxConcurrentTasks = Checks.atLeast("maxConcurrentTasks", n, 1);
        return copy;
    }

    /** How often the session's worker says it is alive. The default is 5 seconds. */
    public SessionOptions heartbeatInterval(Duration interval) {
        var copy = copy();
        copy.heartbeatInterval = Checks.aboveZero(interval);
        return copy;
    }

    public Duration creationTimeout() {
        return creationTimeout;
    }

    public Duration executionTimeout() {
        return executionTimeout;
    }

    public int maxConcurrentTasks() {
        return maxConcurrentTasks;
    }

    public Duration heartbeatInterval() {
        return heartbeatInterval;
    }
}
