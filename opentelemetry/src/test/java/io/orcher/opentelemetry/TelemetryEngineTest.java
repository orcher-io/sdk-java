package io.orcher.opentelemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.orcher.Client;
import io.orcher.StartWorkflowOptions;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.Worker;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** On an engine, where a run is put aside at each wait and its code replayed. */
@EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
class TelemetryEngineTest {
    @Task(name = "telemetry-flaky")
    static String flaky(TaskContext ctx, String said) {
        if (ctx.attempt() == 1) {
            throw new IllegalStateException("not yet");
        }
        return said;
    }

    @Workflow(name = "telemetry-waits")
    static String waits(WorkflowContext ctx, String said) {
        ctx.sleep(Duration.ofSeconds(1));
        String heard = ctx.executeTask(TelemetryEngineTest::flaky, said).await();
        ctx.sleep(Duration.ofSeconds(1));
        return heard;
    }

    @Test
    void aRunIsOneTraceAndCountedOnce() throws Exception {
        var sent = InMemorySpanExporter.create();
        var reader = InMemoryMetricReader.create();
        var openTelemetry =
                OpenTelemetrySdk.builder()
                        .setTracerProvider(
                                SdkTracerProvider.builder()
                                        .addSpanProcessor(SimpleSpanProcessor.create(sent))
                                        .setIdGenerator(RunIdGenerator.create())
                                        .build())
                        .setMeterProvider(
                                SdkMeterProvider.builder().registerMetricReader(reader).build())
                        .build();
        String queue = "telemetry-" + UUID.randomUUID();
        String server = System.getenv("ORCHER_TEST_SERVER");
        var worker =
                Worker.builder()
                        .serverUrl(server)
                        .taskQueue(queue)
                        .definitions(TelemetryEngineTest.class)
                        .interceptor(TracingInterceptor.create().openTelemetry(openTelemetry))
                        .interceptor(MetricsInterceptor.create().openTelemetry(openTelemetry))
                        .build();
        Thread running = Thread.ofVirtual().start(worker::run);
        String run;
        try (var client = Client.connect(server)) {
            var handle =
                    client.startWorkflow(
                            TelemetryEngineTest::waits,
                            "hello",
                            StartWorkflowOptions.taskQueue(queue));
            assertEquals("hello", handle.result(Duration.ofSeconds(60)));
            run = handle.runId();
        } finally {
            worker.shutdown();
            running.join();
        }

        RunIds ids = RunIds.of(run);
        var spans = sent.getFinishedSpanItems();
        assertEquals(3, spans.size(), spans.toString());
        for (var span : spans) {
            assertEquals(ids.trace(), span.getTraceId());
            boolean workflow = span.getName().equals("workflow.telemetry-waits");
            assertTrue(workflow || span.getName().equals("task.telemetry-flaky"), span.getName());
            assertEquals(workflow ? SpanId.getInvalid() : ids.span(), span.getParentSpanId());
            if (workflow) {
                assertEquals(ids.span(), span.getSpanId());
                long took = span.getEndEpochNanos() - span.getStartEpochNanos();
                assertTrue(took >= 2_000_000_000L, "took " + took);
            }
        }
        var counts = MetricsInterceptorTest.counts(reader);
        String type = " {orcher.workflow.type=telemetry-waits}";
        String task = " {orcher.task.name=telemetry-flaky}";
        assertEquals(1, counts.get("orcher.worker.workflow.started" + type), counts.toString());
        assertEquals(1, counts.get("orcher.worker.workflow.completed" + type));
        assertEquals(2, counts.get("orcher.worker.task.started" + task));
        assertEquals(1, counts.get("orcher.worker.task.retry" + task));
    }
}
