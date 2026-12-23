package io.orcher;

import java.util.List;

/** A part of a list of workflows. */
public final class WorkflowPage {
    private final List<WorkflowSummary> workflows;
    private final byte[] nextPageToken;

    WorkflowPage(io.orcher.internal.proto.client.WorkflowPage page) {
        this.workflows = page.getWorkflowsList().stream().map(WorkflowSummary::new).toList();
        this.nextPageToken = page.getNextPageToken().toByteArray();
    }

    public List<WorkflowSummary> workflows() {
        return workflows;
    }

    /** Whether a page comes after this one. */
    public boolean hasNextPage() {
        return nextPageToken.length > 0;
    }

    /** What the options for the next page take. It is empty on the last. */
    public byte[] nextPageToken() {
        return nextPageToken.clone();
    }
}
