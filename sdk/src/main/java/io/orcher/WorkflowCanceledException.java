package io.orcher;

/**
 * Says that the workflow has been asked to cancel. It is thrown once, by the first wait after the
 * request. Every later call works as usual, so the workflow can clean up. A workflow that then
 * throws it on ends as cancelled.
 */
public class WorkflowCanceledException extends OrcherException {
    private static final long serialVersionUID = 1L;

    public WorkflowCanceledException() {
        super("workflow was canceled");
    }
}
