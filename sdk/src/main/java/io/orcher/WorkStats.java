package io.orcher;

import io.orcher.internal.proto.host.WorkMetrics;

/** The work a worker handed to its code and reported back, in {@link WireMetrics#work}. */
public final class WorkStats {
    private final WorkMetrics work;

    WorkStats(WorkMetrics work) {
        this.work = work;
    }

    /** The times that a workflow's code was asked to go on. */
    public long activations() {
        return work.getActivations();
    }

    /** The entries of history that came with the {@link #activations}. */
    public long activationJournalEntries() {
        return work.getActivationJournalEntries();
    }

    /** The answers to the {@link #activations}, failures included. */
    public long workflowReports() {
        return work.getWorkflowReports();
    }

    /** The commands in the {@link #workflowReports}. */
    public long workflowCommands() {
        return work.getWorkflowCommands();
    }

    /** The {@link #workflowReports} that were a failure. */
    public long workflowFailures() {
        return work.getWorkflowFailures();
    }

    /** The task attempts. */
    public long tasks() {
        return work.getTasks();
    }

    /** The size of the inputs of the {@link #tasks}. */
    public long taskInputBytes() {
        return work.getTaskInputBytes();
    }

    /** The outcomes of the {@link #tasks}, failures included. */
    public long taskReports() {
        return work.getTaskReports();
    }

    /** The size of the results in the {@link #taskReports}. */
    public long taskResultBytes() {
        return work.getTaskResultBytes();
    }

    /** The {@link #taskReports} that were a failure. */
    public long taskFailures() {
        return work.getTaskFailures();
    }

    @Override
    public String toString() {
        return "WorkStats[activations="
                + activations()
                + ", workflowReports="
                + workflowReports()
                + ", workflowFailures="
                + workflowFailures()
                + ", tasks="
                + tasks()
                + ", taskReports="
                + taskReports()
                + ", taskFailures="
                + taskFailures()
                + "]";
    }
}
