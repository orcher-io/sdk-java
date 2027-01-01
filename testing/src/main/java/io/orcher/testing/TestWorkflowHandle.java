package io.orcher.testing;

import com.google.protobuf.ByteString;
import io.orcher.OrcherException;
import io.orcher.TypeOf;
import io.orcher.UpdateFailedException;
import io.orcher.UpdateRejectedException;
import io.orcher.WorkflowRef;
import io.orcher.WorkflowStatus;
import io.orcher.internal.Codec;
import io.orcher.internal.Registry.HandlerDefinition;
import io.orcher.internal.proto.kernel.End;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.FailureCode;
import io.orcher.internal.proto.kernel.QueryAnswer;
import io.orcher.internal.proto.kernel.QueryAsked;
import io.orcher.internal.proto.kernel.UpdateAnswer;
import io.orcher.internal.proto.kernel.UpdateArrived;
import java.lang.reflect.Type;
import java.util.Optional;

/**
 * Works with a workflow in a test environment.
 *
 * @param <O> what the workflow returns
 */
@SuppressWarnings("overloads") // only a lambda is ambiguous, and those are refused
public final class TestWorkflowHandle<O> {
    private final TestWorkflowEnvironment env;
    private final String workflowId;
    private final Type output;

    TestWorkflowHandle(TestWorkflowEnvironment env, String workflowId, Type output) {
        this.env = env;
        this.workflowId = workflowId;
        this.output = output;
    }

    private TestRun run() {
        return env.runs.get(workflowId);
    }

    public String workflowId() {
        return workflowId;
    }

    /**
     * Runs the workflow to its end, moving the clock on whenever everything waits for it, and
     * returns its result.
     *
     * @throws io.orcher.WorkflowException when it ended without one
     * @throws IllegalStateException when it waits for something that will never come, or its code
     *     is not deterministic. The message says what
     */
    @SuppressWarnings("unchecked") // the processor took both types from one method
    public O result() {
        TestRun run = env.finish(workflowId);
        if (run.ended.problem() != null) {
            throw run.ended.problem();
        }
        return (O)
                env.codec.decode(
                        run.ended.result(),
                        output,
                        "the result of workflow \"" + run.name() + "\"");
    }

    /** Where the workflow is now. */
    public WorkflowStatus status() {
        env.work();
        return run().ended == null ? WorkflowStatus.RUNNING : run().ended.status();
    }

    /** Sends the workflow an event, and runs it until it waits again. */
    public void sendEvent(String eventName, Object value) {
        ByteString data = env.codec.encode(value, "event \"" + eventName + "\"");
        checkOpen("an event");
        env.sendEvent(workflowId, eventName, Codec.payload(data));
        env.work();
    }

    /** Sends the workflow an event that has no value. */
    public void sendEvent(String eventName) {
        sendEvent(eventName, null);
    }

    private void checkOpen(String what) {
        if (run().ended != null) {
            throw new IllegalStateException(
                    "workflow \"" + workflowId + "\" has ended, so it does not take " + what);
        }
    }

    /** Asks the workflow a question. */
    public <A, R> R query(WorkflowRef.Function<A, R> query, A args) {
        return ask(query, args);
    }

    /** Asks the workflow a question. */
    public <R> R query(WorkflowRef.NoInputFunction<R> query) {
        return ask(query, null);
    }

    /** Asks the workflow a question. */
    public <T, A, R> R query(WorkflowRef.Method<T, A, R> query, A args) {
        return ask(query, args);
    }

    /** Asks the workflow a question. */
    public <T, R> R query(WorkflowRef.NoInputMethod<T, R> query) {
        return ask(query, null);
    }

    /** Asks the workflow to change, and returns what its handler returned. */
    public <A, R> R update(WorkflowRef.Function<A, R> update, A args) {
        return change(update, args);
    }

    /** Asks the workflow to change. */
    public <A> void update(WorkflowRef.Action<A> update, A args) {
        change(update, args);
    }

    /** Asks the workflow to change, and returns what its handler returned. */
    public <R> R update(WorkflowRef.NoInputFunction<R> update) {
        return change(update, null);
    }

    /** Asks the workflow to change. */
    public void update(WorkflowRef.NoInputAction update) {
        change(update, null);
    }

    /** Asks the workflow to change, and returns what its handler returned. */
    public <T, A, R> R update(WorkflowRef.Method<T, A, R> update, A args) {
        return change(update, args);
    }

    /** Asks the workflow to change. */
    public <T, A> void update(WorkflowRef.ActionMethod<T, A> update, A args) {
        change(update, args);
    }

    /** Asks the workflow to change, and returns what its handler returned. */
    public <T, R> R update(WorkflowRef.NoInputMethod<T, R> update) {
        return change(update, null);
    }

    /** Asks the workflow to change. */
    public <T> void update(WorkflowRef.NoInputActionMethod<T> update) {
        change(update, null);
    }

    private <R> R ask(WorkflowRef query, Object args) {
        HandlerDefinition definition = env.registry.query(query);
        String what = "query \"" + definition.name + "\"";
        ByteString data = env.codec.encode(args, "the argument of " + what);
        env.work();
        QueryAnswer answer =
                run().ask(
                                QueryAsked.newBuilder()
                                        .setQueryId("query")
                                        .setName(definition.name)
                                        .addArgs(Codec.payload(data))
                                        .build());
        if (answer == null) {
            throw new IllegalStateException(
                    "workflow \"" + workflowId + "\" failed, so it answers no query");
        }
        if (answer.hasFailure()) {
            throw new OrcherException(answer.getFailure().getMessage());
        }
        return decode(answer.getValue().getData(), definition.output(), "the answer of " + what);
    }

    private <R> R change(WorkflowRef update, Object args) {
        HandlerDefinition definition = env.registry.update(update);
        String what = "update \"" + definition.name + "\"";
        ByteString data = env.codec.encode(args, "the argument of " + what);
        env.work();
        checkOpen("an update");
        if (run().asleep) {
            throw new IllegalStateException(
                    "workflow \""
                            + workflowId
                            + "\" waits to be retried, so nothing answers an update; move the clock"
                            + " on first");
        }
        UpdateAnswer answer =
                run().update(
                                UpdateArrived.newBuilder()
                                        .setUpdateId("update")
                                        .setName(definition.name)
                                        .addArgs(Codec.payload(data))
                                        .build());
        env.work();
        if (answer == null) {
            throw new IllegalStateException(
                    "workflow \"" + workflowId + "\" failed before it answered the update",
                    run().ended == null ? null : run().ended.problem());
        }
        if (answer.hasRejected()) {
            Failure why = answer.getRejected();
            throw new UpdateRejectedException(
                    why.getMessage(), why.getErrorType(), workflowId, run().runId());
        }
        if (answer.hasFailed()) {
            Failure why = answer.getFailed();
            throw new UpdateFailedException(
                    why.getMessage(), why.getErrorType(), workflowId, run().runId());
        }
        return decode(answer.getValue().getData(), definition.output(), "the answer of " + what);
    }

    @SuppressWarnings("unchecked") // the caller or the processor gave the type
    private <R> R decode(ByteString data, Type type, String what) {
        return (R) env.codec.decode(data, type, what);
    }

    /** What the workflow keeps under {@code key} with setState. */
    public <T> Optional<T> getState(String key, Class<T> type) {
        return state(key, type);
    }

    /** {@link #getState(String, Class)} for a type with arguments. */
    public <T> Optional<T> getState(String key, TypeOf<T> type) {
        return state(key, type.type());
    }

    private <T> Optional<T> state(String key, Type type) {
        env.work();
        ByteString data = run().state.getOrDefault(key, ByteString.EMPTY);
        return Optional.ofNullable(this.<T>decode(data, type, "the state \"" + key + "\""));
    }

    /** Asks the workflow to cancel, and runs it until it waits again. */
    public void cancel() {
        run().cancel();
        env.work();
    }

    /** Ends the workflow at once. */
    public void terminate(String reason) {
        if (run().ended == null) {
            run().end(
                            End.END_TERMINATED,
                            Failure.newBuilder()
                                    .setMessage(reason)
                                    .setCode(FailureCode.FAILURE_CODE_TERMINATED)
                                    .build());
        }
        env.work();
    }
}
