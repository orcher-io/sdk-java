package io.orcher.internal;

import java.time.Duration;

/** The calls only the test library has (testlib/). */
final class TestCore {
    private TestCore() {}

    static native int echo(long runtime, long id, byte[] data, long delayMillis);

    static native int ended(long runtime, long id);

    static native int panic(long runtime, long id);

    static native int connect(long runtime, long id, byte[] url);

    /** Logs an encoded record, as the core library would. */
    static native void log(byte[] record);

    static Core core() {
        System.setProperty(LibraryFile.PROPERTY, System.getProperty("orcher.test.library"));
        return Core.get();
    }

    static byte[] echo(Core core, byte[] data, Duration delay)
            throws CoreException, InterruptedException {
        return core.call(id -> echo(core.runtime(), id, data, delay.toMillis())).data();
    }
}
