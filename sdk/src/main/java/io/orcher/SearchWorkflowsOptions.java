package io.orcher;

import com.google.protobuf.ByteString;
import io.orcher.internal.proto.client.SearchWorkflows;

/** Which page of a search to return. */
public final class SearchWorkflowsOptions {
    private static final SearchWorkflowsOptions DEFAULTS =
            new SearchWorkflowsOptions(SearchWorkflows.getDefaultInstance());

    final SearchWorkflows call;

    private SearchWorkflowsOptions(SearchWorkflows call) {
        this.call = call;
    }

    /** The first page, of the engine's size. */
    public static SearchWorkflowsOptions defaults() {
        return DEFAULTS;
    }

    /** At most how many a page has. The default is the engine's. */
    public SearchWorkflowsOptions pageSize(int size) {
        int checked = Checks.atLeast("the page size", size, 1);
        return new SearchWorkflowsOptions(call.toBuilder().setPageSize(checked).build());
    }

    /** Continues after the page that gave this {@link WorkflowPage#nextPageToken}. */
    public SearchWorkflowsOptions pageToken(byte[] token) {
        return new SearchWorkflowsOptions(
                call.toBuilder().setPageToken(ByteString.copyFrom(token)).build());
    }
}
