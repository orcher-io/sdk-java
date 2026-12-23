package io.orcher;

/**
 * Runs tasks on one worker, for a series of tasks that share what is on it, such as a downloaded
 * file or a loaded model.
 *
 * <pre>{@code
 * try (var session = ctx.createSession()) {
 *     String path = session.executeTask(Videos::download, url).await();
 *     return session.executeTask(Videos::transcode, path).await();
 * }
 * }</pre>
 */
@SuppressWarnings("overloads") // only a lambda is ambiguous, and those are refused
public interface SessionContext extends AutoCloseable {
    /** Calls a task on the session's worker. */
    <I, O> TaskCall<O> executeTask(TaskRef.Function<I, O> task, I input);

    /** Calls a task on the session's worker, one that returns nothing. */
    <I> TaskCall<Void> executeTask(TaskRef.Action<I> task, I input);

    /** Calls a task on the session's worker, one that takes nothing. */
    <O> TaskCall<O> executeTask(TaskRef.NoInputFunction<O> task);

    /** Calls a task on the session's worker, one that takes and returns nothing. */
    TaskCall<Void> executeTask(TaskRef.NoInputAction task);

    /** Calls a task on the session's worker, one that is an instance method. */
    <T, I, O> TaskCall<O> executeTask(TaskRef.Method<T, I, O> task, I input);

    /** Calls a task on the session's worker, one that is an instance method and returns nothing. */
    <T, I> TaskCall<Void> executeTask(TaskRef.ActionMethod<T, I> task, I input);

    /** Calls a task on the session's worker, one that is an instance method and takes nothing. */
    <T, O> TaskCall<O> executeTask(TaskRef.NoInputMethod<T, O> task);

    /**
     * Calls a task on the session's worker, one that is an instance method and takes and returns
     * nothing.
     */
    <T> TaskCall<Void> executeTask(TaskRef.NoInputActionMethod<T> task);

    /**
     * Ends the session, so that its worker has room for another. It doesn't wait. Calling it again
     * does nothing.
     */
    void complete();

    /** {@link #complete}. */
    @Override
    default void close() {
        complete();
    }

    /** Whether the session can still run tasks. */
    boolean isOpen();

    String sessionId();

    /** The worker the session is on. */
    String workerIdentity();

    /** The queue that only the session's worker serves. */
    String sessionQueue();
}
