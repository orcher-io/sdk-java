package io.orcher;

import io.orcher.internal.proto.host.MethodMetrics;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/** What a worker measured of one method of the engine, in {@link WireMetrics#methods}. */
public final class MethodStats {
    private final MethodMetrics method;
    private final Map<Integer, Long> statusErrors;
    private final List<Long> latencyBuckets;

    MethodStats(MethodMetrics method) {
        this.method = method;
        this.statusErrors = Map.copyOf(method.getStatusErrorsMap());
        this.latencyBuckets = List.copyOf(method.getLatencyBucketsList());
    }

    /** The calls made, retries included. */
    public long calls() {
        return method.getCalls();
    }

    /** The calls that the engine answered with an error, by gRPC status code. */
    public Map<Integer, Long> statusErrors() {
        return statusErrors;
    }

    /** The calls that failed before the engine answered. */
    public long transportErrors() {
        return method.getTransportErrors();
    }

    /** The calls that repeated an earlier one. */
    public long retries() {
        return method.getRetries();
    }

    /**
     * The calls by how long the engine took to answer. Each bucket has the calls that took at most
     * its bound in {@link WireMetrics#latencyBounds} and longer than the one before. The last has
     * those that took longer than every bound.
     */
    public List<Long> latencyBuckets() {
        return latencyBuckets;
    }

    /** How long all calls took together. */
    public Duration latencyTotal() {
        return Duration.of(method.getLatencyTotalUs(), ChronoUnit.MICROS);
    }

    @Override
    public String toString() {
        return "MethodStats[calls="
                + calls()
                + ", statusErrors="
                + statusErrors
                + ", transportErrors="
                + transportErrors()
                + ", retries="
                + retries()
                + ", latencyTotal="
                + latencyTotal()
                + "]";
    }
}
