package io.orcher;

/**
 * Works with a child workflow.
 *
 * @param <O> what the child returns
 */
public interface ChildWorkflowHandle<O> {
    String workflowId();

    /** The child's run id, or empty until the workflow has waited for something after the start. */
    String runId();

    /** The name the child's workflow is defined under. */
    String workflowType();

    /**
     * Waits for the child to end, and returns its result.
     *
     * @throws ChildWorkflowFailedException when it ended without one
     * @throws WorkflowCanceledException when the workflow learns here that it was asked to cancel
     */
    O result();

    /** Sends the child an event, which it takes with {@link WorkflowContext#waitForEvent}. */
    void sendEvent(String eventName, Object value);

    /** Sends the child an event without a value. */
    default void sendEvent(String eventName) {
        sendEvent(eventName, null);
    }

    /** Asks the child to cancel. It has no effect on a child that has ended. */
    void cancel();
}
