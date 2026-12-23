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
}
