package io.orcher;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * What a workflow does everything durable through.
 *
 * <p>It belongs to the workflow's own thread and to the branches started with {@link #async}. Used
 * from any other thread it throws {@link IllegalStateException}. The SDK implements it; a later
 * version may add methods.
 */
@SuppressWarnings("overloads") // only a lambda is ambiguous, and those are refused
public interface WorkflowContext {
    /** Calls a task. It runs whether or not its result is waited for. */
    <I, O> TaskCall<O> executeTask(TaskRef.Function<I, O> task, I input);

    /** Calls a task that returns nothing. */
    <I> TaskCall<Void> executeTask(TaskRef.Action<I> task, I input);

    /** Calls a task that takes nothing. */
    <O> TaskCall<O> executeTask(TaskRef.NoInputFunction<O> task);

    /** Calls a task that takes and returns nothing. */
    TaskCall<Void> executeTask(TaskRef.NoInputAction task);

    /** Calls a task that is an instance method. */
    <T, I, O> TaskCall<O> executeTask(TaskRef.Method<T, I, O> task, I input);

    /** Calls a task that is an instance method and returns nothing. */
    <T, I> TaskCall<Void> executeTask(TaskRef.ActionMethod<T, I> task, I input);

    /** Calls a task that is an instance method and takes nothing. */
    <T, O> TaskCall<O> executeTask(TaskRef.NoInputMethod<T, O> task);

    /** Calls a task that is an instance method and takes and returns nothing. */
    <T> TaskCall<Void> executeTask(TaskRef.NoInputActionMethod<T> task);

    /**
     * Runs a workflow as a child of this one, for its result. Its worker may be another program.
     */
    <I, O> ChildWorkflowCall<O> executeChildWorkflow(WorkflowRef.Function<I, O> workflow, I input);

    /** Runs a child workflow that returns nothing. */
    <I> ChildWorkflowCall<Void> executeChildWorkflow(WorkflowRef.Action<I> workflow, I input);

    /** Runs a child workflow that takes nothing. */
    <O> ChildWorkflowCall<O> executeChildWorkflow(WorkflowRef.NoInputFunction<O> workflow);

    /** Runs a child workflow that takes and returns nothing. */
    ChildWorkflowCall<Void> executeChildWorkflow(WorkflowRef.NoInputAction workflow);

    /** Runs a child workflow that another program runs. */
    <T, I, O> ChildWorkflowCall<O> executeChildWorkflow(
            WorkflowRef.Method<T, I, O> workflow, I input);

    /** Runs a child workflow that another program runs and that returns nothing. */
    <T, I> ChildWorkflowCall<Void> executeChildWorkflow(
            WorkflowRef.ActionMethod<T, I> workflow, I input);

    /** Runs a child workflow that another program runs and that takes nothing. */
    <T, O> ChildWorkflowCall<O> executeChildWorkflow(WorkflowRef.NoInputMethod<T, O> workflow);

    /** Runs a child workflow that another program runs and that takes and returns nothing. */
    <T> ChildWorkflowCall<Void> executeChildWorkflow(WorkflowRef.NoInputActionMethod<T> workflow);

    /**
     * Starts a workflow as a child of this one, to work with while it runs.
     *
     * <pre>{@code
     * var child = ctx.startChildWorkflow(Billing::bill, order).workflowId("bill-7").handle();
     * child.sendEvent("approved", true);
     * String receipt = child.result();
     * }</pre>
     */
    <I, O> ChildWorkflowStart<O> startChildWorkflow(WorkflowRef.Function<I, O> workflow, I input);

    /** Starts a child workflow that returns nothing. */
    <I> ChildWorkflowStart<Void> startChildWorkflow(WorkflowRef.Action<I> workflow, I input);

    /** Starts a child workflow that takes nothing. */
    <O> ChildWorkflowStart<O> startChildWorkflow(WorkflowRef.NoInputFunction<O> workflow);

    /** Starts a child workflow that takes and returns nothing. */
    ChildWorkflowStart<Void> startChildWorkflow(WorkflowRef.NoInputAction workflow);

    /** Starts a child workflow that another program runs. */
    <T, I, O> ChildWorkflowStart<O> startChildWorkflow(
            WorkflowRef.Method<T, I, O> workflow, I input);

    /** Starts a child workflow that another program runs and that returns nothing. */
    <T, I> ChildWorkflowStart<Void> startChildWorkflow(
            WorkflowRef.ActionMethod<T, I> workflow, I input);

    /** Starts a child workflow that another program runs and that takes nothing. */
    <T, O> ChildWorkflowStart<O> startChildWorkflow(WorkflowRef.NoInputMethod<T, O> workflow);

    /** Starts a child workflow that another program runs and that takes and returns nothing. */
    <T> ChildWorkflowStart<Void> startChildWorkflow(WorkflowRef.NoInputActionMethod<T> workflow);

    /**
     * Waits for an event sent to the workflow under {@code eventName}, and returns what was sent.
     * Each event is taken once, the oldest first, and one that came before the wait is taken at
     * once.
     *
     * @throws WorkflowCanceledException when the workflow learns here that it was asked to cancel
     */
    <T> T waitForEvent(String eventName, Class<T> type);

    /** {@link #waitForEvent(String, Class)} for a type with arguments. */
    <T> T waitForEvent(String eventName, TypeOf<T> type);

    /** {@link #waitForEvent(String, Class)} for an event whose value is not needed. */
    void waitForEvent(String eventName);

    /**
     * {@link #waitForEvent(String, Class)} for at most {@code timeout}. It is empty when no event
     * came in that time, and for an event without a value. An event that comes later is kept for
     * the next wait.
     */
    <T> Optional<T> waitForEventWithTimeout(String eventName, Class<T> type, Duration timeout);

    /** {@link #waitForEventWithTimeout(String, Class, Duration)} for a type with arguments. */
    <T> Optional<T> waitForEventWithTimeout(String eventName, TypeOf<T> type, Duration timeout);

    /**
     * {@link #waitForEventWithTimeout(String, Class, Duration)} for an event whose value is not
     * needed.
     *
     * @return whether one came in that time
     */
    boolean waitForEventWithTimeout(String eventName, Duration timeout);

    /**
     * Answers a query in this run with {@code handler}, which can read the workflow's own
     * variables. It takes the place of the query's own method.
     */
    <A, R> void registerQueryHandler(WorkflowRef.Function<A, R> query, Handler<A, R> handler);

    /** Answers a query that is asked with nothing. */
    <R> void registerQueryHandler(WorkflowRef.NoInputFunction<R> query, Callable<R> handler);

    /** Answers a query that an interface declares. */
    <T, A, R> void registerQueryHandler(WorkflowRef.Method<T, A, R> query, Handler<A, R> handler);

    /** Answers a query that an interface declares and that is asked with nothing. */
    <T, R> void registerQueryHandler(WorkflowRef.NoInputMethod<T, R> query, Callable<R> handler);

    /**
     * Handles an update in this run with {@code handler}, which can read and change the workflow's
     * own variables. It takes the place of the update's own method.
     */
    <A, R> void registerUpdateHandler(WorkflowRef.Function<A, R> update, Handler<A, R> handler);

    /** Handles an update that is asked with nothing. */
    <R> void registerUpdateHandler(WorkflowRef.NoInputFunction<R> update, Callable<R> handler);

    /** Handles an update that an interface declares. */
    <T, A, R> void registerUpdateHandler(WorkflowRef.Method<T, A, R> update, Handler<A, R> handler);

    /** Handles an update that an interface declares and that is asked with nothing. */
    <T, R> void registerUpdateHandler(WorkflowRef.NoInputMethod<T, R> update, Callable<R> handler);

    /** {@link #createSession(SessionOptions)} with the defaults. */
    default SessionContext createSession() {
        return createSession(SessionOptions.defaults());
    }

    /**
     * Holds one worker for a series of tasks that share what is on it. It waits for a worker of the
     * workflow's queue that has room.
     *
     * @throws TaskFailedException when none has in time
     */
    SessionContext createSession(SessionOptions options);

    /**
     * Ends this run and starts the workflow again with {@code input} and an empty history, under
     * the same workflow id, once the workflow throws what this returns:
     *
     * <pre>{@code
     * throw ctx.restartFresh(next);
     * }</pre>
     *
     * <p>A workflow that goes on for long does it from time to time, since a run gets slower to
     * replay as its history grows.
     */
    RestartFresh restartFresh(Object input);

    /** {@link #restartFresh(Object)} for a workflow that takes nothing. */
    default RestartFresh restartFresh() {
        return restartFresh(null);
    }

    /**
     * Whether the run takes the new side of a change to the workflow's code, so that runs started
     * before the change finish as they began.
     *
     * <pre>{@code
     * if (ctx.patched("fraud-check")) {
     *     ...the new code
     * } else {
     *     ...the code as it was
     * }
     * }</pre>
     *
     * <p>It is false for a run whose history already went past this point without the change, and
     * true for every other. Once no run from before the change is left, the old side can go.
     *
     * @param patchId names the change, and is unique within the workflow
     */
    boolean patched(String patchId);

    /**
     * Waits. The engine keeps the time, so the wait outlives this worker.
     *
     * @throws WorkflowCanceledException when the workflow learns here that it was asked to cancel
     */
    void sleep(Duration duration);

    /**
     * Runs {@code step} once and records what it returned, so that a replay reads the recorded
     * value and does not run it again. It is for a quick call whose answer the workflow needs; work
     * that can fail and be retried is a task.
     *
     * <p>The value is recorded as JSON, and returned as it reads back.
     *
     * @throws StepFailedException when the step threw an exception, which is recorded too
     */
    <T> T execute(String stepName, Class<T> type, Callable<T> step);

    /** {@link #execute(String, Class, Callable)} for a type with arguments. */
    <T> T execute(String stepName, TypeOf<T> type, Callable<T> step);

    /** {@link #execute(String, Class, Callable)} for a step without a value. */
    void execute(String stepName, Action step);

    /**
     * Runs {@code branch} beside the rest of the workflow, for steps that follow one another while
     * others go on. Branches take turns, each running until it waits, in an order that a replay
     * repeats. Threads and executors do not, and cannot use the context.
     *
     * <p>The workflow ends when its own method returns, whether or not its branches have.
     */
    <T> Future<T> async(Callable<T> branch);

    /** {@link #async(Callable)} for a branch without a result. */
    Future<Void> async(Action branch);

    /**
     * Keeps a value for the rest of the run. It is rebuilt by replay, so it costs no call to the
     * engine.
     */
    void setState(String key, Object value);

    /** The value {@link #setState} kept, if there is one. */
    <T> Optional<T> getState(String key, Class<T> type);

    /** {@link #getState(String, Class)} for a type with arguments. */
    <T> Optional<T> getState(String key, TypeOf<T> type);

    /** The workflow's clock. */
    WorkflowTime time();

    /** Random values that a replay repeats. */
    WorkflowRandom random();

    /** The workflow's id, the same for every run of it. */
    String workflowId();

    /** This run's id. */
    String runId();

    /** The name the workflow is defined under. */
    String workflowType();

    /** The queue the workflow runs on. */
    String taskQueue();

    /** The namespace the workflow runs in. */
    String namespace();

    /** Which attempt of the workflow this is, from 1. */
    int attempt();

    /**
     * Whether the code is repeating what it already did before. It is for not logging or counting
     * twice. An effect must not depend on it: that belongs in a task or in {@link #execute}.
     *
     * <p>It is also true in a finally block that runs because the worker puts a waiting run aside.
     * The code runs again from its start when the wait is over.
     */
    boolean isReplaying();

    /**
     * Whether the workflow has learned that it was asked to cancel: a wait threw {@link
     * WorkflowCanceledException}.
     */
    boolean isCancelRequested();
}
