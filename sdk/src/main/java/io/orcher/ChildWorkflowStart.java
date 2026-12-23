package io.orcher;

import java.time.Duration;

/**
 * A child workflow that the workflow started without waiting for it. Options are chained on it, and
 * {@link #handle} ends them.
 *
 * @param <O> what the child returns
 */
public interface ChildWorkflowStart<O> {
    /** Names the child. By default it gets an id of its own, the same on every replay. */
    ChildWorkflowStart<O> workflowId(String id);

    /** The queue the child runs on. The default is the parent's. */
    ChildWorkflowStart<O> taskQueue(String queue);

    /** How long the child may take in all. */
    ChildWorkflowStart<O> executionTimeout(Duration timeout);

    /** What happens to the child when the parent ends first. */
    ChildWorkflowStart<O> orphanPolicy(OrphanPolicy policy);

    /** Runs the child again when it fails. By default it is not retried. */
    ChildWorkflowStart<O> retryPolicy(RetryPolicy policy);

    /** A handle to work with the child. It doesn't wait for the child. */
    ChildWorkflowHandle<O> handle();
}
