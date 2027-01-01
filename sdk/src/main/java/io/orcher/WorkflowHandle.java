package io.orcher;

import com.google.protobuf.ByteString;
import io.orcher.internal.Registry.HandlerDefinition;
import io.orcher.internal.Times;
import io.orcher.internal.proto.client.Cancel;
import io.orcher.internal.proto.client.ClientCall;
import io.orcher.internal.proto.client.Describe;
import io.orcher.internal.proto.client.GetStatus;
import io.orcher.internal.proto.client.ReadStream;
import io.orcher.internal.proto.client.Reset;
import io.orcher.internal.proto.client.SendEvent;
import io.orcher.internal.proto.client.Terminate;
import io.orcher.internal.proto.client.WaitForResult;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.function.Function;

/**
 * Works with a workflow that was started.
 *
 * <p>Its calls throw {@link WorkflowException} for what is about the workflow, and {@link
 * ClientException} for what is not.
 *
 * @param <O> what the workflow returns
 */
@SuppressWarnings("overloads") // only a lambda is ambiguous, and those are refused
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

    private io.orcher.internal.proto.client.WorkflowRef.Builder ref() {
        return io.orcher.internal.proto.client.WorkflowRef.newBuilder()
                .setWorkflowId(workflowId)
                .setRunId(runId);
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
        return WorkflowStatus.of(
                client.call(
                                workflowId,
                                ClientCall.newBuilder()
                                        .setGetStatus(GetStatus.newBuilder().setWorkflow(ref())),
                                null)
                        .getStatus());
    }

    /** How the workflow is doing. */
    public WorkflowDescription describe() {
        return new WorkflowDescription(
                client.call(
                                workflowId,
                                ClientCall.newBuilder()
                                        .setDescribe(Describe.newBuilder().setWorkflow(ref())),
                                null)
                        .getDescription());
    }

    /**
     * Sends the workflow an event, which it takes with {@link WorkflowContext#waitForEvent}. One
     * that comes before the workflow waits for it is kept.
     */
    public void sendEvent(String eventName, Object value) {
        ByteString data = client.codec.encode(value, "the event \"" + eventName + "\"");
        client.call(
                workflowId,
                ClientCall.newBuilder()
                        .setSendEvent(
                                SendEvent.newBuilder()
                                        .setWorkflow(ref())
                                        .setEventName(eventName)
                                        .setPayload(data)),
                null);
    }

    /** Sends the workflow an event without a value. */
    public void sendEvent(String eventName) {
        sendEvent(eventName, null);
    }

    /** Asks the workflow a question, and returns the answer. */
    public <A, R> R query(WorkflowRef.Function<A, R> query, A args) {
        return askQuery(query, args);
    }

    /** Asks a query asked with nothing. */
    public <R> R query(WorkflowRef.NoInputFunction<R> query) {
        return askQuery(query, null);
    }

    /** Asks a query that an interface declares. */
    public <T, A, R> R query(WorkflowRef.Method<T, A, R> query, A args) {
        return askQuery(query, args);
    }

    /** Asks a query that an interface declares and that is asked with nothing. */
    public <T, R> R query(WorkflowRef.NoInputMethod<T, R> query) {
        return askQuery(query, null);
    }

    /**
     * Asks the workflow to change its state, and returns what its handler returned. It waits until
     * the workflow has made the change.
     */
    public <A, R> R update(WorkflowRef.Function<A, R> update, A args) {
        return askUpdate(update, args, UpdateOptions.defaults());
    }

    /** Asks for an update asked with nothing. */
    public <R> R update(WorkflowRef.NoInputFunction<R> update) {
        return askUpdate(update, null, UpdateOptions.defaults());
    }

    /** Asks for an update that an interface declares. */
    public <T, A, R> R update(WorkflowRef.Method<T, A, R> update, A args) {
        return askUpdate(update, args, UpdateOptions.defaults());
    }

    /** Asks for an update that an interface declares and that is asked with nothing. */
    public <T, R> R update(WorkflowRef.NoInputMethod<T, R> update) {
        return askUpdate(update, null, UpdateOptions.defaults());
    }

    /** Asks for an update that returns nothing. */
    public <A> void update(WorkflowRef.Action<A> update, A args) {
        askUpdate(update, args, UpdateOptions.defaults());
    }

    /** Asks for an update that takes and returns nothing. */
    public void update(WorkflowRef.NoInputAction update) {
        askUpdate(update, null, UpdateOptions.defaults());
    }

    /** Asks for an update that an interface declares and that returns nothing. */
    public <T, A> void update(WorkflowRef.ActionMethod<T, A> update, A args) {
        askUpdate(update, args, UpdateOptions.defaults());
    }

    /** Asks for an update that an interface declares and that takes and returns nothing. */
    public <T> void update(WorkflowRef.NoInputActionMethod<T> update) {
        askUpdate(update, null, UpdateOptions.defaults());
    }

    /** Asks for an update, with options. */
    public <A, R> R update(WorkflowRef.Function<A, R> update, A args, UpdateOptions options) {
        return askUpdate(update, args, options);
    }

    /** Asks for an update asked with nothing, with options. */
    public <R> R update(WorkflowRef.NoInputFunction<R> update, UpdateOptions options) {
        return askUpdate(update, null, options);
    }

    /** Asks for an update that an interface declares, with options. */
    public <T, A, R> R update(WorkflowRef.Method<T, A, R> update, A args, UpdateOptions options) {
        return askUpdate(update, args, options);
    }

    /**
     * Asks for an update that an interface declares and that is asked with nothing, with options.
     */
    public <T, R> R update(WorkflowRef.NoInputMethod<T, R> update, UpdateOptions options) {
        return askUpdate(update, null, options);
    }

    /** Asks for an update that returns nothing, with options. */
    public <A> void update(WorkflowRef.Action<A> update, A args, UpdateOptions options) {
        askUpdate(update, args, options);
    }

    /** Asks for an update that takes and returns nothing, with options. */
    public void update(WorkflowRef.NoInputAction update, UpdateOptions options) {
        askUpdate(update, null, options);
    }

    /** Asks for an update that an interface declares and that returns nothing, with options. */
    public <T, A> void update(
            WorkflowRef.ActionMethod<T, A> update, A args, UpdateOptions options) {
        askUpdate(update, args, options);
    }

    /**
     * Asks for an update that an interface declares and that takes and returns nothing, with
     * options.
     */
    public <T> void update(WorkflowRef.NoInputActionMethod<T> update, UpdateOptions options) {
        askUpdate(update, null, options);
    }

    private <R> R askQuery(WorkflowRef query, Object args) {
        var definition = client.registry.query(query);
        return ask(
                "query \"" + definition.name + "\"",
                definition,
                args,
                data ->
                        ClientCall.newBuilder()
                                .setQuery(
                                        io.orcher.internal.proto.client.Query.newBuilder()
                                                .setWorkflow(ref())
                                                .setQueryName(definition.name)
                                                .setArgs(data)));
    }

    private <R> R askUpdate(WorkflowRef update, Object args, UpdateOptions options) {
        var definition = client.registry.update(update);
        return ask(
                "update \"" + definition.name + "\"",
                definition,
                args,
                data ->
                        ClientCall.newBuilder()
                                .setUpdate(
                                        io.orcher.internal.proto.client.Update.newBuilder()
                                                .setWorkflow(ref())
                                                .setUpdateName(definition.name)
                                                .setUpdateId(options.updateId)
                                                .setArgs(data)));
    }

    @SuppressWarnings("unchecked") // the processor took both types from one method
    private <R> R ask(
            String what,
            HandlerDefinition definition,
            Object args,
            Function<ByteString, ClientCall.Builder> call) {
        ByteString data = client.codec.encode(args, "the argument of " + what);
        return (R)
                client.codec.decode(
                        client.call(workflowId, call.apply(data), null).getValue(),
                        definition.output(),
                        "the answer of " + what);
    }

    /** Reads a stream that the workflow's tasks write, from its start. */
    public StreamReader stream(String name) {
        return new StreamReader(client, name, ReadStream.newBuilder().setWorkflow(ref()));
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

    /**
     * Runs the workflow again from an entry of its history: what came up to it is kept and what
     * came after is not. A handle from {@link Client#startWorkflow} stays on the old run; use
     * {@link #forRun} for the new.
     *
     * @param targetEventId the entry's number
     * @return the id of the new run
     */
    public String reset(long targetEventId, String reason) {
        return client.call(
                        workflowId,
                        ClientCall.newBuilder()
                                .setReset(
                                        Reset.newBuilder()
                                                .setWorkflow(ref())
                                                .setEventId(targetEventId)
                                                .setReason(reason)),
                        null)
                .getResetTo()
                .getRunId();
    }

    /** A handle on one run of the workflow, in place of the latest. */
    public WorkflowHandle<O> forRun(String runId) {
        return new WorkflowHandle<>(client, workflowId, runId, output);
    }
}
