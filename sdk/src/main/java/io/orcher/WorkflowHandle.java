package io.orcher;

import com.google.protobuf.ByteString;
import io.orcher.internal.Times;
import io.orcher.internal.proto.client.Cancel;
import io.orcher.internal.proto.client.ClientCall;
import io.orcher.internal.proto.client.GetStatus;
import io.orcher.internal.proto.client.Terminate;
import io.orcher.internal.proto.client.WaitForResult;
import io.orcher.internal.proto.client.WorkflowRef;
import java.lang.reflect.Type;
import java.time.Duration;

/**
 * Works with a workflow that was started.
 *
 * <p>Its calls throw {@link WorkflowException} for what is about the workflow, and {@link
 * ClientException} for what is not.
 *
 * @param <O> what the workflow returns
 */
public final class WorkflowHandle<O> {
    private final Client client;
    private final String workflowId;
    private final String runId;
    private final Type output;

    WorkflowHandle(Client client, String workflowId, String runId, Type output) {
        this.client = client;
        this.workflowId = workflowId;
        this.runId = runId;
        this.output = output;
    }

    public String workflowId() {
        return workflowId;
    }

    /** The run the handle is for, or empty for the latest. */
    public String runId() {
        return runId;
    }

    private WorkflowRef.Builder ref() {
        return WorkflowRef.newBuilder().setWorkflowId(workflowId).setRunId(runId);
    }

    /**
     * Waits for the workflow to end, for as long as it takes, and returns its result.
     *
     * @throws WorkflowException when it ended without one
     */
    public O result() {
        return result(WaitForResult.newBuilder(), null);
    }

    /**
     * {@link #result()} for at most {@code timeout}, after which it throws a {@link
     * ClientException} with {@link ErrorCode#TIMEOUT}.
     */
    public O result(Duration timeout) {
        Checks.aboveZero(timeout);
        return result(WaitForResult.newBuilder().setWait(Times.of(timeout)), timeout);
    }

    @SuppressWarnings("unchecked") // the processor took the type from the workflow's method
    private O result(WaitForResult.Builder wait, Duration timeout) {
        ByteString value =
                client.call(
                                workflowId,
                                ClientCall.newBuilder().setWaitForResult(wait.setWorkflow(ref())),
                                timeout)
                        .getResult()
                        .getValue();
        return (O)
                client.codec.decode(value, output, "the result of workflow \"" + workflowId + "\"");
    }

    /** Where the workflow is now. */
    public WorkflowStatus status() {
        String status =
                client.call(
                                workflowId,
                                ClientCall.newBuilder()
                                        .setGetStatus(GetStatus.newBuilder().setWorkflow(ref())),
                                null)
                        .getStatus()
                        .name();
        for (WorkflowStatus known : WorkflowStatus.values()) {
            if (status.equals("WORKFLOW_STATUS_" + known.name())) {
                return known;
            }
        }
        return WorkflowStatus.UNSPECIFIED;
    }

    /**
     * Asks the workflow to cancel. Its next wait throws {@link WorkflowCanceledException}, and it
     * may clean up before it ends.
     */
    public void cancel() {
        cancel(Cancel.newBuilder());
    }

    /**
     * {@link #cancel()} with a limit.
     *
     * @param cleanupTimeout how long the workflow may clean up for before the engine terminates it
     */
    public void cancel(Duration cleanupTimeout) {
        cancel(Cancel.newBuilder().setCleanupTimeout(Times.of(Checks.aboveZero(cleanupTimeout))));
    }

    private void cancel(Cancel.Builder cancel) {
        client.call(workflowId, ClientCall.newBuilder().setCancel(cancel.setWorkflow(ref())), null);
    }

    /** Ends the workflow at once, with no chance to clean up. */
    public void terminate(String reason) {
        client.call(
                workflowId,
                ClientCall.newBuilder()
                        .setTerminate(Terminate.newBuilder().setWorkflow(ref()).setReason(reason)),
                null);
    }
}
