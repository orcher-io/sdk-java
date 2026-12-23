package io.orcher;

import io.orcher.internal.Times;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** A run of a workflow as lists report it. */
public class WorkflowSummary {
    private final io.orcher.internal.proto.client.WorkflowSummary summary;

    WorkflowSummary(io.orcher.internal.proto.client.WorkflowSummary summary) {
        this.summary = summary;
    }

    public String workflowId() {
        return summary.getWorkflow().getWorkflowId();
    }

    public String runId() {
        return summary.getWorkflow().getRunId();
    }

    public String workflowType() {
        return summary.getWorkflowType();
    }

    public String taskQueue() {
        return summary.getTaskQueue();
    }

    public String namespace() {
        return summary.getNamespace();
    }

    public WorkflowStatus status() {
        return WorkflowStatus.of(summary.getStatus());
    }

    /** When it started. Empty until a worker has it. */
    public Optional<Instant> startTime() {
        return summary.hasStartTime()
                ? Optional.of(Times.of(summary.getStartTime()))
                : Optional.empty();
    }

    /** When it ended. Empty while it runs. */
    public Optional<Instant> closeTime() {
        return summary.hasCloseTime()
                ? Optional.of(Times.of(summary.getCloseTime()))
                : Optional.empty();
    }

    /** How long it ran. Empty while it runs. */
    public Optional<Duration> executionDuration() {
        return summary.hasExecutionDuration()
                ? Optional.of(Times.of(summary.getExecutionDuration()))
                : Optional.empty();
    }

    /** How many entries its history has. */
    public long journalLength() {
        return summary.getJournalLength();
    }

    /** The parent of a child workflow, or empty. */
    public String parentWorkflowId() {
        return summary.getParent().getWorkflow().getWorkflowId();
    }

    /** The parent's run of a child workflow, or empty. */
    public String parentRunId() {
        return summary.getParent().getWorkflow().getRunId();
    }

    public Map<String, String> labels() {
        return summary.getLabelsMap();
    }

    public Map<String, String> annotations() {
        return summary.getAnnotationsMap();
    }

    public List<String> tags() {
        return List.copyOf(summary.getTagsList());
    }

    public String startedBy() {
        return summary.getStartedBy();
    }

    public int attempt() {
        return summary.getAttempt();
    }

    /** When it runs again and again, or empty. */
    public String cronSchedule() {
        return summary.getCronSchedule();
    }

    @Override
    public String toString() {
        return getClass().getSimpleName()
                + "[workflowId="
                + workflowId()
                + ", runId="
                + runId()
                + ", workflowType="
                + workflowType()
                + ", status="
                + status()
                + "]";
    }
}
