package io.orcher.opentelemetry;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The ids of the trace of a run and of its workflow's span. Workers of every version and language
 * must agree on them.
 */
record RunIds(String trace, String span) {
    /** The ids that the next span on this thread is to have, for {@link RunIdGenerator}. */
    static final ThreadLocal<RunIds> NEXT = new ThreadLocal<>();

    /** Whether the program made a {@link RunIdGenerator}. */
    static volatile boolean generated;

    static RunIds of(String run) {
        byte[] hash;
        try {
            hash =
                    MessageDigest.getInstance("SHA-256")
                            .digest(run.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // Every Java has it.
        }
        var hex = HexFormat.of();
        return new RunIds(hex.formatHex(hash, 0, 16), hex.formatHex(hash, 16, 24));
    }

    /** Whether to trace it. Every SDK decides the same, as OpenTelemetry's own ratio does in Go. */
    boolean sampled(double ratio) {
        long low = ByteBuffer.wrap(HexFormat.of().parseHex(trace)).getLong(8);
        return ratio >= 1 || low >>> 1 < (long) (ratio * 0x1p63);
    }
}
