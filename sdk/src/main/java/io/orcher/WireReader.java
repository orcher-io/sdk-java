package io.orcher;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.internal.CoreException;
import java.util.Optional;

/** Reads what a host measured, until the host is freed. */
final class WireReader {
    /** A host that can be asked for its measurements. */
    @FunctionalInterface
    interface Source {
        io.orcher.internal.proto.host.WireMetrics wireMetrics()
                throws CoreException, InvalidProtocolBufferException;
    }

    private Source source;
    private io.orcher.internal.proto.host.WireMetrics last;

    /** Begins to read a host that has started. */
    synchronized void start(Source source) {
        this.source = source;
        read();
    }

    /** Reads the host a last time. It is not asked again, so it can be freed. */
    synchronized void stop() {
        read();
        source = null;
    }

    synchronized Optional<WireMetrics> metrics() {
        read();
        return Optional.ofNullable(last).map(WireMetrics::new);
    }

    /** Keeps what was read before if the host does not answer. */
    private void read() {
        if (source == null) {
            return;
        }
        try {
            last = source.wireMetrics();
        } catch (CoreException | InvalidProtocolBufferException e) {
            // The next read may do better.
        }
    }
}
