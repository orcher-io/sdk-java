package io.orcher;

import java.time.Duration;

/**
 * A restart of the workflow, which happens when the workflow throws it. Options are chained on it.
 *
 * <pre>{@code
 * throw ctx.restartFresh(next).taskQueue("orders-v2");
 * }</pre>
 *
 * <p>It is not a failure, and code around it must let it pass.
 */
public abstract class RestartFresh extends RuntimeException {
    private static final long serialVersionUID = 1L;

    protected RestartFresh() {
        super("the workflow restarts with a fresh history", null, false, false);
    }

    /**
     * Starts a workflow of another name in this one's place, such as a new version of it. The
     * default is this one.
     */
    public abstract RestartFresh workflowType(String name);

    /** The queue the new run goes to. The default is this run's. */
    public abstract RestartFresh taskQueue(String queue);

    /** How long the new run may take in all. */
    public abstract RestartFresh timeout(Duration timeout);

    /** How the new run is retried. The default is this run's policy. */
    public abstract RestartFresh retryPolicy(RetryPolicy policy);
}
