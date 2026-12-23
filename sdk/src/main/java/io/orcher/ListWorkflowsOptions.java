package io.orcher;

import com.google.protobuf.ByteString;
import io.orcher.internal.proto.client.ListWorkflows;
import java.util.List;

/**
 * Which workflows to list. The default is all of them.
 *
 * <pre>{@code
 * ListWorkflowsOptions.defaults().taskQueue("orders").status(WorkflowStatus.RUNNING)
 * }</pre>
 */
public final class ListWorkflowsOptions {
    private static final ListWorkflowsOptions DEFAULTS =
            new ListWorkflowsOptions(ListWorkflows.getDefaultInstance());

    final ListWorkflows call;

    private ListWorkflowsOptions(ListWorkflows call) {
        this.call = call;
    }

    /** All workflows, the last started first, in pages of the engine's size. */
    public static ListWorkflowsOptions defaults() {
        return DEFAULTS;
    }

    public ListWorkflowsOptions workflowType(String type) {
        return new ListWorkflowsOptions(call.toBuilder().setWorkflowType(type).build());
    }

    public ListWorkflowsOptions taskQueue(String queue) {
        return new ListWorkflowsOptions(call.toBuilder().setTaskQueue(queue).build());
    }

    /** Lists those in any of these. An engine as of 0.7.15 uses only the first. */
    public ListWorkflowsOptions status(WorkflowStatus... statuses) {
        var wire = List.of(statuses).stream().map(WorkflowStatus::wire).toList();
        return new ListWorkflowsOptions(
                call.toBuilder().clearStatuses().addAllStatuses(wire).build());
    }

    /**
     * The default is {@link ListOrder#START_TIME_DESCENDING}. An engine as of 0.7.15 knows no
     * other.
     */
    public ListWorkflowsOptions order(ListOrder order) {
        var wire = io.orcher.internal.proto.client.ListOrder.valueOf(order.wire);
        return new ListWorkflowsOptions(call.toBuilder().setOrder(wire).build());
    }

    /** At most how many a page has. The default is the engine's. */
    public ListWorkflowsOptions pageSize(int size) {
        int checked = Checks.atLeast("the page size", size, 1);
        return new ListWorkflowsOptions(call.toBuilder().setPageSize(checked).build());
    }

    /** Continues after the page that gave this {@link WorkflowPage#nextPageToken}. */
    public ListWorkflowsOptions pageToken(byte[] token) {
        return new ListWorkflowsOptions(
                call.toBuilder().setPageToken(ByteString.copyFrom(token)).build());
    }
}
