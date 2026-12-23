package io.orcher.internal;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * One line of a workflow's code, on a virtual thread of its own. It runs only while the runner lets
 * it: the two take turns.
 */
final class Coroutine {
    private final Thread thread;
    private final Semaphore turn = new Semaphore(0);
    private final Semaphore back = new Semaphore(0);
    private boolean started;
    private boolean done;

    /** Whether what it waits for has come; null when it waits for nothing. */
    private BooleanSupplier ready;

    Coroutine(String name, Runnable body) {
        thread =
                Thread.ofVirtual()
                        .name(name)
                        .unstarted(
                                () -> {
                                    try {
                                        body.run();
                                    } finally {
                                        done = true;
                                        back.release();
                                    }
                                });
    }

    boolean isDone() {
        return done;
    }

    boolean isReady() {
        return ready == null || ready.getAsBoolean();
    }

    boolean isCurrentThread() {
        return Thread.currentThread() == thread;
    }

    /** Whether it has code that waits. */
    boolean isWaiting() {
        return started && !done;
    }

    void interrupt() {
        thread.interrupt();
    }

    /** Gives it the turn. {@link #awaitBack} says when it gives it up. */
    void resume() {
        ready = null;
        if (started) {
            turn.release();
        } else {
            started = true;
            thread.start();
        }
    }

    boolean awaitBack(long nanos) {
        boolean interrupted = false;
        try {
            long until = System.nanoTime() + nanos;
            while (true) {
                try {
                    return back.tryAcquire(until - System.nanoTime(), TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    // The answer still has to be given.
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    void awaitBack() {
        back.acquireUninterruptibly();
    }

    /** Called by its own code: gives up the turn until {@code ready}. */
    void park(BooleanSupplier ready) {
        this.ready = ready;
        back.release();
        turn.acquireUninterruptibly();
    }
}
