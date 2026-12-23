package io.orcher;

import io.orcher.internal.Times;
import io.orcher.internal.proto.client.WorkflowConfig;
import java.time.Duration;
import java.util.Optional;

/** A run in full: its summary, how much it waits for, and what it runs under. */
public final class WorkflowDescription extends WorkflowSummary {
    private final io.orcher.internal.proto.client.WorkflowDescription description;
    private final WorkflowConfig config;

    WorkflowDescription(io.orcher.internal.proto.client.WorkflowDescription description) {
        super(description.getSummary());
        this.description = description;
        this.config = description.getConfig();
    }

    public int pendingTasks() {
        return description.getPendingTasks();
    }

    public int pendingTimers() {
        return description.getPendingTimers();
    }

    public int pendingEvents() {
        return description.getPendingEvents();
    }

    /**
     * {@link StartWorkflowOptions#workflowExecutionTimeout}. Empty when there is none or the engine
     * doesn't say. As of 0.7.15 it says nothing of the timeouts or the retry policy.
     */
    public Optional<Duration> executionTimeout() {
        return config.hasExecutionTimeout()
                ? Optional.of(Times.of(config.getExecutionTimeout()))
                : Optional.empty();
    }

    /** {@link StartWorkflowOptions#workflowRunTimeout}, as {@link #executionTimeout}. */
    public Optional<Duration> runTimeout() {
        return config.hasRunTimeout()
                ? Optional.of(Times.of(config.getRunTimeout()))
                : Optional.empty();
    }

    /** {@link StartWorkflowOptions#workflowTaskTimeout}, as {@link #executionTimeout}. */
    public Optional<Duration> taskTimeout() {
        return config.hasTaskTimeout()
                ? Optional.of(Times.of(config.getTaskTimeout()))
                : Optional.empty();
    }

    /** How the workflow is retried. Empty when it isn't or the engine doesn't say. */
    public Optional<RetryPolicy> retryPolicy() {
        if (!config.hasRetryPolicy()) {
            return Optional.empty();
        }
        var policy = config.getRetryPolicy();
        int attempts = policy.getMaxAttempts();
        return Optional.of(
                RetryPolicy.maxAttempts(attempts == 0 ? RetryPolicy.UNLIMITED : attempts)
                        .initialInterval(Times.of(policy.getInitialInterval()))
                        .maxInterval(Times.of(policy.getMaxInterval()))
                        .backoffCoefficient(policy.getBackoffCoefficient())
                        .nonRetryableErrorTypes(
                                policy.getNonRetryableErrorsList().toArray(String[]::new)));
    }
}
