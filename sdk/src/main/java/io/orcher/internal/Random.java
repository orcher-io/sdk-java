package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.WorkflowRandom;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** The values sdk-core's generator (xoshiro256**) gives for the same seed in any language. */
final class Random implements WorkflowRandom {
    static final int SEED_BYTES = 32;

    private long s0;
    private long s1;
    private long s2;
    private long s3;

    Random(ByteString seed) {
        var words = seed.asReadOnlyByteBuffer().order(ByteOrder.LITTLE_ENDIAN).asLongBuffer();
        s0 = words.get();
        s1 = words.get();
        s2 = words.get();
        s3 = words.get();
        if ((s0 | s1 | s2 | s3) == 0) {
            // The generator can't leave this state.
            s0 = 1;
        }
    }

    /** One that gives the values {@code other} is about to. */
    Random(Random other) {
        s0 = other.s0;
        s1 = other.s1;
        s2 = other.s2;
        s3 = other.s3;
    }

    /** The next 64 random bits. */
    long next() {
        long result = Long.rotateLeft(s1 * 5, 7) * 9;
        long t = s1 << 17;
        s2 ^= s0;
        s3 ^= s1;
        s1 ^= s2;
        s0 ^= s3;
        s2 ^= t;
        s3 = Long.rotateLeft(s3, 45);
        return result;
    }

    /** A number from 0 up to but not including {@code n}, both without a sign. */
    private long below(long n) {
        long threshold = Long.remainderUnsigned(-n, n);
        while (true) {
            long x = next();
            if (Long.compareUnsigned(x, threshold) >= 0) {
                return Long.remainderUnsigned(x, n);
            }
        }
    }

    @Override
    public String uuid() {
        long high = Long.reverseBytes(next());
        long low = Long.reverseBytes(next());
        return new UUID(
                        high & 0xffffffffffff0fffL | 0x4000L,
                        low & 0x3fffffffffffffffL | 0x8000000000000000L)
                .toString();
    }

    @Override
    public double random() {
        return (next() >>> 11) * 0x1.0p-53;
    }

    @Override
    public long randomRange(long low, long high) {
        if (low >= high) {
            throw new IllegalArgumentException("there is no number from " + low + " up to " + high);
        }
        return low + below(high - low);
    }

    @Override
    public boolean bool() {
        return next() < 0;
    }

    @Override
    public <T> T choose(List<T> items) {
        if (items.isEmpty()) {
            throw new IllegalArgumentException("there are no items to choose from");
        }
        return items.get((int) below(items.size()));
    }

    @Override
    public <T> List<T> chooseMultiple(List<T> items, int count) {
        count = Math.max(Math.min(count, items.size()), 0);
        var chosen = new ArrayList<>(items);
        for (int i = 0; i < count; i++) {
            Collections.swap(chosen, i, i + (int) below(chosen.size() - i));
        }
        return new ArrayList<>(chosen.subList(0, count));
    }

    @Override
    public void shuffle(List<?> items) {
        for (int i = items.size() - 1; i > 0; i--) {
            Collections.swap(items, i, (int) below(i + 1));
        }
    }
}
