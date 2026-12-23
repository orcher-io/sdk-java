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
     */
    boolean isReplaying();

    /**
     * Whether the workflow has learned that it was asked to cancel: a wait threw {@link
     * WorkflowCanceledException}.
     */
    boolean isCancelRequested();
}
