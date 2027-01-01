package io.orcher;

import io.orcher.internal.proto.client.IdReusePolicy;
import java.time.Duration;
import java.util.Optional;

/**
 * How a workflow starts.
 *
 * <pre>{@code
 * StartWorkflowOptions.taskQueue("orders").workflowId("order-1")
 * }</pre>
 */
public final class StartWorkflowOptions {
    final String taskQueue;
    String workflowId;
    Duration executionTimeout;
    Duration runTimeout;
    Duration taskTimeout;
    String cronSchedule = "";
    RetryPolicy retryPolicy;
    private WorkflowIdReusePolicy idReusePolicy; // null: the engine's default
    int priority;

    private StartWorkflowOptions(String taskQueue) {
        if (taskQueue == null || taskQueue.isEmpty()) {
            throw new IllegalArgumentException("a workflow needs a task queue");
        }
        this.taskQueue = taskQueue;
    }

    private StartWorkflowOptions copy() {
        var copy = new StartWorkflowOptions(taskQueue);
        copy.workflowId = workflowId;
        copy.executionTimeout = executionTimeout;
        copy.runTimeout = runTimeout;
        copy.taskTimeout = taskTimeout;
        copy.cronSchedule = cronSchedule;
        copy.retryPolicy = retryPolicy;
        copy.idReusePolicy = idReusePolicy;
        copy.priority = priority;
        return copy;
    }

    /** Starts it on the queue its worker serves. */
    public static StartWorkflowOptions taskQueue(String taskQueue) {
        return new StartWorkflowOptions(taskQueue);
    }

    /**
     * Names the workflow. The default is a random UUID. An id of your own, such as an order's,
     * starts the workflow once: see {@link #workflowIdReusePolicy}.
     */
    public StartWorkflowOptions workflowId(String workflowId) {
        if (workflowId == null || workflowId.isEmpty()) {
            throw new IllegalArgumentException("the workflow id is empty");
        }
        var copy = copy();
        copy.workflowId = workflowId;
        return copy;
    }

    /** How long the workflow may take in all, its retries and restarts included. */
    public StartWorkflowOptions workflowExecutionTimeout(Duration timeout) {
        var copy = copy();
        copy.executionTimeout = Checks.aboveZero(timeout);
        return copy;
    }

    /** How long one run of it may take. */
    public StartWorkflowOptions workflowRunTimeout(Duration timeout) {
        var copy = copy();
        copy.runTimeout = Checks.aboveZero(timeout);
        return copy;
    }

    /** How long a worker has to take it one step on. */
    public StartWorkflowOptions workflowTaskTimeout(Duration timeout) {
        var copy = copy();
        copy.taskTimeout = Checks.aboveZero(timeout);
        return copy;
    }

    /** Starts it again and again, such as {@code "0 9 * * *"} for every day at nine. */
    public StartWorkflowOptions cronSchedule(String schedule) {
        var copy = copy();
        copy.cronSchedule = schedule;
        return copy;
    }

    /** Runs it again when it fails. By default it is not retried. */
    public StartWorkflowOptions retryPolicy(RetryPolicy policy) {
        var copy = copy();
        copy.retryPolicy = policy;
        return copy;
    }

    /**
     * What to do when the id has been used. The default is the engine's: {@link
     * WorkflowIdReusePolicy#REJECT_DUPLICATE} from engine NEXT_ENGINE, and {@link
     * WorkflowIdReusePolicy#ALLOW_DUPLICATE} before it.
     */
    public StartWorkflowOptions workflowIdReusePolicy(WorkflowIdReusePolicy policy) {
        var copy = copy();
        copy.idReusePolicy = policy;
        return copy;
    }

    /** The policy as the engine is asked for it, which has its own default when none was set. */
    IdReusePolicy idReusePolicy() {
        return idReusePolicy == null
                ? IdReusePolicy.ID_REUSE_POLICY_UNSPECIFIED
                : IdReusePolicy.valueOf("ID_REUSE_POLICY_" + idReusePolicy.name());
    }

    /** Runs it before waiting workflows of a lower priority. */
    public StartWorkflowOptions priority(int priority) {
        var copy = copy();
        copy.priority = Checks.notNegative("a priority", priority);
        return copy;
    }

    /** The queue it starts on. */
    public String taskQueue() {
        return taskQueue;
    }

    /** Its id, unless it is to be random. */
    public Optional<String> workflowId() {
        return Optional.ofNullable(workflowId);
    }

    /** How long it may take in all, if that is limited. */
    public Optional<Duration> workflowExecutionTimeout() {
        return Optional.ofNullable(executionTimeout);
    }

    /** How long one run may take, if that is limited. */
    public Optional<Duration> workflowRunTimeout() {
        return Optional.ofNullable(runTimeout);
    }

    /** How it is retried, if it is. */
    public Optional<RetryPolicy> retryPolicy() {
        return Optional.ofNullable(retryPolicy);
    }

    /** What to do when its id has been used, unless that is left to the engine. */
    public Optional<WorkflowIdReusePolicy> workflowIdReusePolicy() {
        return Optional.ofNullable(idReusePolicy);
    }
}
