package io.orcher.internal;

/**
 * The core library's functions, one for each in sdk-core's {@code orcher_core.h}, which says what
 * they do. Handles are addresses in the library, 0 for none. Messages are their encoded bytes, null
 * or empty for none. The library copies what it is given before a call returns, and never calls
 * into Java.
 */
final class NativeCore {
    private NativeCore() {}

    static native int abiVersion();

    static native long runtimeNew(int workerThreads);

    /**
     * Waits up to {@code timeoutMillis} for finished requests ({@code orcher_wait}), and writes as
     * many as the arrays hold to their first places. An answer without bytes is null.
     *
     * @return how many it wrote
     */
    static native int poll(
            long runtime,
            long[] ids,
            long[] statuses,
            long[] handles,
            byte[][] data,
            long timeoutMillis);

    static native void cancel(long runtime, long id);

    /**
     * Sets the least severe level the library keeps records of, 0 for none.
     *
     * @return the level before, or -1 for a number that is no level
     */
    static native int logLevel(int level);

    // Calls that wait: each returns 0 once it is started, and its answer comes from poll.

    /** Starts a worker's host. Its answer carries the host's handle. */
    static native int hostStart(long runtime, long id, byte[] options);

    /**
     * The next record the library logged. The records are the process's, so one request is enough.
     */
    static native int logNext(long runtime, long id);

    static native int hostShutdown(long host, long id);

    static native int hostNextActivation(long host, long id);

    static native int hostNextTask(long host, long id);

    static native int hostNextActorOperation(long host, long id);

    static native int hostCompleteActivation(long host, long id, byte[] result);

    static native int hostCompleteTask(long host, long id, byte[] outcome);

    static native int hostCompleteActorOperation(long host, long id, byte[] result);

    static native int hostTaskCancelled(long host, long id, byte[] token);

    static native int hostAppendStream(long host, long id, byte[] append);

    static native int hostGetState(long host, long id, byte[] call);

    static native int hostSetState(long host, long id, byte[] call);

    static native int hostDeleteState(long host, long id, byte[] call);

    static native int hostListStateKeys(long host, long id, byte[] call);

    static native int clientCall(long client, long id, byte[] call);

    // Calls that never wait: each returns its status, and writes its answer or its error, if it has
    // one, to the first place of answer.

    static native long hostHeartbeat(long host, byte[] heartbeat, byte[][] answer);

    static native long hostCheckpointActivation(long host, byte[] progress, byte[][] answer);

    static native long hostReleaseRun(long host, byte[] runId, byte[][] answer);

    static native long hostReportPressure(long host, byte[] pressure, byte[][] answer);

    static native long hostWireMetrics(long host, byte[][] answer);

    /** Writes the client's handle to the first place of {@code client}. */
    static native long clientConnect(long runtime, byte[] options, long[] client, byte[][] answer);

    /** Frees the handle. The host was shut down before, and no call uses it. */
    static native void hostFree(long host);

    /** Frees the handle. No call uses it. */
    static native void clientFree(long client);
}
