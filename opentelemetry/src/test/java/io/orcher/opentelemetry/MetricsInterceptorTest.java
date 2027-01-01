package io.orcher.opentelemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.data.PointData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.orcher.WorkflowCanceledException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class MetricsInterceptorTest {
    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final MetricsInterceptor metrics =
            MetricsInterceptor.create()
                    .openTelemetry(
                            OpenTelemetrySdk.builder()
                                    .setMeterProvider(
                                            SdkMeterProvider.builder()
                                                    .registerMetricReader(reader)
                                                    .build())
                                    .build());

    /** How often each was counted or timed, by its name and labels. */
    static Map<String, Long> counts(InMemoryMetricReader reader) {
        var counts = new TreeMap<String, Long>();
        for (MetricData metric : reader.collectAllMetrics()) {
            for (var point : metric.getLongSumData().getPoints()) {
                counts.put(name(metric, point), point.getValue());
            }
            for (var point : metric.getHistogramData().getPoints()) {
                counts.put(name(metric, point), point.getCount());
            }
        }
        return counts;
    }

    private static String name(MetricData metric, PointData point) {
        return metric.getName() + " " + new LinkedHashMap<>(point.getAttributes().asMap());
    }

    @Test
    void aRunIsCountedAndTimedOnce() throws Exception {
        Instant started = Instant.now().minusSeconds(20);
        metrics.workflow(Contexts.workflow(started, true, false), "in", (ctx, input) -> "ok");
        assertEquals(Map.of(), counts(reader));
        metrics.workflow(Contexts.workflow(started, false, false), "in", (ctx, input) -> "ok");
        String type = "{orcher.workflow.type=checkout}";
        assertEquals(
                Map.of(
                        "orcher.worker.workflow.started " + type,
                        1L,
                        "orcher.worker.workflow.completed " + type,
                        1L,
                        "orcher.worker.workflow.duration"
                                + " {orcher.outcome=completed, orcher.workflow.type=checkout}",
                        1L),
                counts(reader));
        for (MetricData metric : reader.collectAllMetrics()) {
            for (var point : metric.getHistogramData().getPoints()) {
                assertEquals("s", metric.getUnit());
                assertTrue(point.getSum() >= 20 && point.getSum() < 60, "" + point.getSum());
                assertEquals(2_592_000, point.getBoundaries().getLast());
            }
        }
    }

    @Test
    void aCancelledRunIsNotAFailure() {
        assertThrows(
                WorkflowCanceledException.class,
                () ->
                        metrics.workflow(
                                Contexts.workflow(Instant.now(), false, true),
                                "in",
                                (ctx, input) -> {
                                    throw new WorkflowCanceledException();
                                }));
        assertEquals(
                Map.of(
                        "orcher.worker.workflow.started {orcher.workflow.type=checkout}",
                        1L,
                        "orcher.worker.workflow.duration"
                                + " {orcher.outcome=cancelled, orcher.workflow.type=checkout}",
                        1L),
                counts(reader));
    }

    @Test
    void attemptsAndOperationsAreCounted() throws Exception {
        assertThrows(
                IllegalStateException.class,
                () ->
                        metrics.task(
                                Contexts.task(1, false),
                                "in",
                                (ctx, input) -> {
                                    throw new IllegalStateException("no stock");
                                }));
        metrics.task(Contexts.task(2, false), "in", (ctx, input) -> "ok");
        metrics.operation(Contexts.operation(), "in", (ctx, input) -> "ok");
        String task = " {orcher.task.name=charge}";
        String cart = "orcher.actor.name=cart, orcher.actor.operation=add";
        assertEquals(
                Map.of(
                        "orcher.worker.task.started" + task,
                        2L,
                        "orcher.worker.task.failed" + task,
                        1L,
                        "orcher.worker.task.completed" + task,
                        1L,
                        "orcher.worker.task.retry" + task,
                        1L,
                        "orcher.worker.task.duration"
                                + " {orcher.outcome=failed, orcher.task.name=charge}",
                        1L,
                        "orcher.worker.task.duration"
                                + " {orcher.outcome=completed, orcher.task.name=charge}",
                        1L,
                        "orcher.worker.actor.operation.started {" + cart + "}",
                        1L,
                        "orcher.worker.actor.operation.completed {" + cart + "}",
                        1L,
                        "orcher.worker.actor.operation.duration {"
                                + cart
                                + ", orcher.outcome=completed}",
                        1L),
                counts(reader));
    }
}
