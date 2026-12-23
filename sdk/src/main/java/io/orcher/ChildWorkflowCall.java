package io.orcher;

import java.time.Duration;

/**
 * A child workflow that the workflow called for its result. Options are chained on it, and {@link
 * #await} waits for the result.
 *
 * <pre>{@code
 * String receipt = ctx.executeChildWorkflow(Billing::bill, order).taskQueue("billing").await();
 * }</pre>
 *
 * <p>Children called before either is waited for run at the same time.
 *
 * @param <O> what the child returns
 */
public interface ChildWorkflowCall<O> {
    /** Names the child. By default it gets an id of its own, the same on every replay. */
    ChildWorkflowCall<O> workflowId(String id);

    /** The queue the child runs on. The default is the parent's. */
    ChildWorkflowCall<O> taskQueue(String queue);

    /** How long the child may take in all. */
    ChildWorkflowCall<O> executionTimeout(Duration timeout);

    /** What happens to the child when the parent ends first. */
    ChildWorkflowCall<O> orphanPolicy(OrphanPolicy policy);

    /** Runs the child again when it fails. By default it is not retried. */
    ChildWorkflowCall<O> retryPolicy(RetryPolicy policy);

    /**
     * Waits for the child to end, and returns its result.
     *
     * @throws ChildWorkflowFailedException when it ended without one
     * @throws WorkflowCanceledException when the workflow learns here that it was asked to cancel
     */
    O await();
}
