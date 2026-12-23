package io.orcher.internal;

import java.util.function.LongConsumer;

/**
 * An object in the core library. It is freed once it is closed and no call uses it, so no call can
 * reach one that is freed.
 */
final class Handle {
    private final long address;
    private final LongConsumer free;
    private int uses;
    private boolean closed;

    Handle(long address, LongConsumer free) {
        this.address = address;
        this.free = free;
    }

    /**
     * Its address, which stays valid until {@link #release}.
     *
     * @throws IllegalStateException when it is closed
     */
    synchronized long acquire() {
        if (closed) {
            throw new IllegalStateException("it is closed");
        }
        uses++;
        return address;
    }

    synchronized void release() {
        uses--;
        freeIfUnused();
    }

    synchronized void close() {
        if (!closed) {
            closed = true;
            freeIfUnused();
        }
    }

    private void freeIfUnused() {
        if (closed && uses == 0) {
            free.accept(address);
        }
    }
}
