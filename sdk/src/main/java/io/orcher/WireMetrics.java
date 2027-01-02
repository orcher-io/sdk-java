package io.orcher;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * What a worker's calls to the engine have done since it started, and the work it ran. Every count
 * only grows. The core library measures it, the same way for every language. Get one with {@link
 * Worker#wireMetrics()}.
 */
public final class WireMetrics {
    private final Map<String, MethodStats> methods;
    private final WorkStats work;
    private final List<Duration> latencyBounds;

    WireMetrics(io.orcher.internal.proto.host.WireMetrics metrics) {
        this.methods =
                metrics.getMethodsMap().entrySet().stream()
                        .collect(
                                Collectors.toUnmodifiableMap(
                                        Map.Entry::getKey, e -> new MethodStats(e.getValue())));
        this.work = new WorkStats(metrics.getWork());
        this.latencyBounds =
                metrics.getLatencyBucketBoundsMsList().stream().map(Duration::ofMillis).toList();
    }

    /**
     * Each method of the engine that the worker has called, by its gRPC path, such as {@code
     * /orcher.v1.ExecutionService/PollTaskExecution}.
     */
    public Map<String, MethodStats> methods() {
        return methods;
    }

    /** The work the worker handed to its code and reported back. */
    public WorkStats work() {
        return work;
    }

    /**
     * The upper bound of each of {@link MethodStats#latencyBuckets} but the last, which has none.
     */
    public List<Duration> latencyBounds() {
        return latencyBounds;
    }

    @Override
    public String toString() {
        return "WireMetrics[methods=" + methods + ", work=" + work + "]";
    }
}
