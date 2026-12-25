package io.orcher.internal;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.internal.proto.host.LogRecord;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The loaded core library and its runtime, which live as long as the process.
 *
 * <p>Every call that may wait is started with a request id and returns at once. Its answer arrives
 * on the library's queue, which one thread reads. So any number of waiting calls hold one system
 * thread between them, when they are made from virtual threads.
 */
public final class Core {
    /** The version of the library's interface that this SDK speaks. */
    static final int ABI_VERSION = 1;

    /** How many answers one read of the queue takes at most. */
    private static final int BATCH = 64;

    /** Bounds one read of the queue, which ends as soon as there is an answer. */
    private static final long POLL_MILLIS = 60_000;

    /** The id of the request for the library's next log record. Calls count from 1. */
    private static final long LOG_REQUEST = 0;

    private static final long OK = 0;
    private static final long ENDED = 1;
    private static final long CANCELLED = 2;

    /** Starts one call with the request id: 0 once it is started. */
    @FunctionalInterface
    public interface Start {
        int start(long id);
    }

    /**
     * What a call returned.
     *
     * @param ended whether it was a pull that has no more work, and so has no answer
     * @param data the encoded message, empty for none
     * @param handle the host that was started, for the call that starts one
     */
    public record Answer(boolean ended, byte[] data, long handle) {}

    private record Finished(long status, byte[] data, long handle) {}

    private static final class Loaded {
        static final Core CORE = load();

        private static Core load() {
            LibraryFile.load();
            return new Core();
        }
    }

    private final long runtime;
    private final AtomicLong lastId = new AtomicLong();
    private final Map<Long, CompletableFuture<Finished>> waiting = new ConcurrentHashMap<>();

    /** The answers to the log request, of which one runs at a time. */
    private final BlockingQueue<Finished> logged = new LinkedBlockingQueue<>();

    /** Why no answer can arrive any more; null while they can. */
    private volatile Throwable broken;

    private Core() {
        int version = NativeCore.abiVersion();
        if (version != ABI_VERSION) {
            throw new UnsatisfiedLinkError(
                    "the ORCHER core library speaks interface version "
                            + version
                            + ", and this SDK needs "
                            + ABI_VERSION);
        }
        runtime = NativeCore.runtimeNew(0);
        if (runtime == 0) {
            throw new IllegalStateException("the ORCHER core library could not start its runtime");
        }
        NativeCore.logLevel(CoreLog.wanted());
        Thread.ofPlatform().daemon().name("orcher-core").start(this::deliver);
        // On a thread of its own, since a slow log must not hold up the answers.
        Thread.ofPlatform().daemon().name("orcher-core-log").start(this::log);
    }

    /** The core library, loaded by the first call. */
    public static Core get() {
        return Loaded.CORE;
    }

    long runtime() {
        return runtime;
    }

    int waiting() {
        return waiting.size();
    }

    /**
     * Starts a call and waits for its answer.
     *
     * <p>When the thread is interrupted the call is cancelled, and its answer then comes at once.
     * An answer that won the race is returned as usual, with the thread still interrupted, so work
     * the library handed over is never lost.
     *
     * @throws CoreException when the library refuses the call
     * @throws InterruptedException when the call was cancelled
     */
    public Answer call(Start start) throws CoreException, InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        long id = lastId.incrementAndGet();
        CompletableFuture<Finished> arrived = new CompletableFuture<>();
        waiting.put(id, arrived);
        // Looked at after joining the waiting calls, which are failed after it is set.
        if (broken != null) {
            waiting.remove(id);
            throw stopped(broken);
        }
        int started;
        try {
            started = start.start(id);
        } catch (Throwable e) {
            waiting.remove(id);
            throw e;
        }
        if (started != 0) {
            waiting.remove(id);
            throw new IllegalStateException(
                    "the ORCHER core library did not start the call (" + started + ")");
        }

        boolean interrupted = false;
        Finished finished;
        while (true) {
            try {
                finished = arrived.get();
                break;
            } catch (InterruptedException e) {
                if (!interrupted) {
                    interrupted = true;
                    NativeCore.cancel(runtime, id);
                }
            } catch (ExecutionException e) {
                throw stopped(e.getCause());
            }
        }
        // Only this call cancels its request, and only once interrupted.
        if (finished.status == CANCELLED) {
            throw new InterruptedException();
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        byte[] data = finished.data == null ? new byte[0] : finished.data;
        if (finished.status == OK) {
            return new Answer(false, data, finished.handle);
        }
        if (finished.status == ENDED) {
            return new Answer(true, data, 0);
        }
        throw new CoreException(finished.status, data);
    }

    /** A call that never waits, which writes its answer to the first place of the array. */
    @FunctionalInterface
    interface Direct {
        long call(byte[][] answer);
    }

    /**
     * Makes a call that never waits.
     *
     * @throws CoreException when the library refuses it
     */
    static byte[] direct(Direct call) throws CoreException {
        var answer = new byte[1][];
        long status = call.call(answer);
        byte[] data = answer[0] == null ? new byte[0] : answer[0];
        if (status < 0) {
            throw new CoreException(status, data);
        }
        return data;
    }

    private static IllegalStateException stopped(Throwable cause) {
        return new IllegalStateException("the ORCHER core library stopped answering", cause);
    }

    /** Writes what the library logs, for as long as the process lives. */
    private void log() {
        while (NativeCore.logNext(runtime, LOG_REQUEST) == 0) {
            try {
                Finished finished = logged.take();
                if (finished.status != OK) {
                    return;
                }
                CoreLog.write(
                        LogRecord.parseFrom(finished.data == null ? new byte[0] : finished.data));
            } catch (InterruptedException | InvalidProtocolBufferException e) {
                return;
            } catch (RuntimeException e) {
                // The program's log handler failed. The next record may do better.
            }
        }
    }

    /** Hands each answer on the queue to the call waiting for it. */
    private void deliver() {
        long[] ids = new long[BATCH];
        long[] statuses = new long[BATCH];
        long[] handles = new long[BATCH];
        byte[][] data = new byte[BATCH][];
        try {
            while (true) {
                int n = NativeCore.poll(runtime, ids, statuses, handles, data, POLL_MILLIS);
                for (int i = 0; i < n; i++) {
                    Finished finished = new Finished(statuses[i], data[i], handles[i]);
                    if (ids[i] == LOG_REQUEST) {
                        logged.add(finished);
                    } else {
                        CompletableFuture<Finished> arrived = waiting.remove(ids[i]);
                        if (arrived != null) {
                            arrived.complete(finished);
                        }
                    }
                    data[i] = null;
                }
            }
        } catch (Throwable e) {
            // Such as no memory for an answer. Which answers were lost is not known, so every call
            // fails rather than wait for good.
            broken = e;
            waiting.values().forEach(arrived -> arrived.completeExceptionally(e));
            waiting.clear();
        }
    }
}
