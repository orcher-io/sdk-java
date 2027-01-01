package io.orcher.opentelemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.IdGenerator;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.orcher.WorkflowCanceledException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class TracingInterceptorTest {
    // What Go, Python and Rust make of "run-1": its SHA-256.
    private static final String TRACE = "4e65d3fbe8ad6535681b021b30785b12";
    private static final String SPAN = "b6c0e3f8878859a4";

    private final InMemorySpanExporter sent = InMemorySpanExporter.create();

    private OpenTelemetry openTelemetry(IdGenerator ids) {
        return OpenTelemetrySdk.builder()
                .setTracerProvider(
                        SdkTracerProvider.builder()
                                .addSpanProcessor(SimpleSpanProcessor.create(sent))
                                .setIdGenerator(ids)
                                .build())
                .build();
    }

    private TracingInterceptor tracing() {
        return TracingInterceptor.create().openTelemetry(openTelemetry(RunIdGenerator.create()));
    }

    private SpanData only() {
        var spans = sent.getFinishedSpanItems();
        assertEquals(1, spans.size(), spans.toString());
        sent.reset();
        return spans.get(0);
    }

    @Test
    void aRunsSpanHasTheIdsOfTheRun() throws Exception {
        var tracing = tracing();
        Instant started = Instant.now().minus(Duration.ofDays(3));
        assertEquals(
                "ok",
                tracing.workflow(
                        Contexts.workflow(started, false, false), "in", (ctx, input) -> "ok"));
        SpanData span = only();
        assertEquals("workflow.checkout", span.getName());
        assertEquals(TRACE, span.getTraceId());
        assertEquals(SPAN, span.getSpanId());
        assertEquals(SpanId.getInvalid(), span.getParentSpanId());
        assertEquals(StatusCode.OK, span.getStatus().getStatusCode());
        assertEquals("order-1", span.getAttributes().get(Keys.WORKFLOW_ID));
        assertEquals("run-1", span.getAttributes().get(Keys.RUN_ID));
        assertEquals("checkout", span.getAttributes().get(Keys.WORKFLOW_TYPE));
        assertEquals("completed", span.getAttributes().get(Keys.OUTCOME));
        long took = span.getEndEpochNanos() - span.getStartEpochNanos();
        assertTrue(took >= Duration.ofDays(3).toNanos(), "took " + took);

        tracing.workflow(Contexts.workflow(started, true, false), "in", (ctx, input) -> "ok");
        assertTrue(sent.getFinishedSpanItems().isEmpty());
    }

    @Test
    void withoutTheGeneratorARunsSpanIsInTheTraceOfItsTasks() throws Exception {
        RunIdGenerator.create(); // Of some other provider.
        var tracing =
                TracingInterceptor.create().openTelemetry(openTelemetry(IdGenerator.random()));
        tracing.workflow(
                Contexts.workflow(Instant.now(), false, false), "in", (ctx, input) -> "ok");
        SpanData span = only();
        assertEquals(TRACE, span.getTraceId());
        assertNotEquals(SPAN, span.getSpanId());
        assertEquals(SPAN, span.getParentSpanId());
    }

    @Test
    void aClockThatIsBehindMakesNoNegativeSpan() throws Exception {
        tracing()
                .workflow(
                        Contexts.workflow(Instant.now().plusSeconds(60), false, false),
                        "in",
                        (ctx, input) -> "ok");
        SpanData span = only();
        assertEquals(span.getStartEpochNanos(), span.getEndEpochNanos());
    }

    @Test
    void onlyAFailureIsAnError() {
        var failure = new IllegalStateException("no stock");
        var thrown =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                tracing()
                                        .workflow(
                                                Contexts.workflow(Instant.now(), false, false),
                                                "in",
                                                (ctx, input) -> {
                                                    throw failure;
                                                }));
        assertSame(failure, thrown);
        SpanData span = only();
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals("no stock", span.getStatus().getDescription());
        assertEquals("exception", span.getEvents().get(0).getName());
        assertEquals("failed", span.getAttributes().get(Keys.OUTCOME));

        assertThrows(
                WorkflowCanceledException.class,
                () ->
                        tracing()
                                .workflow(
                                        Contexts.workflow(Instant.now(), false, true),
                                        "in",
                                        (ctx, input) -> {
                                            throw new WorkflowCanceledException();
                                        }));
        span = only();
        assertEquals(StatusCode.UNSET, span.getStatus().getStatusCode());
        assertEquals("cancelled", span.getAttributes().get(Keys.OUTCOME));
    }

    @Test
    void aTasksSpanIsUnderTheRunsAndCurrent() throws Exception {
        var during = new SpanContext[1];
        tracing()
                .task(
                        Contexts.task(2, false),
                        "in",
                        (ctx, input) -> {
                            during[0] = Span.current().getSpanContext();
                            return "ok";
                        });
        SpanData span = only();
        assertEquals("task.charge", span.getName());
        assertEquals(TRACE, span.getTraceId());
        assertEquals(SPAN, span.getParentSpanId());
        assertEquals(during[0].getSpanId(), span.getSpanId());
        assertEquals("charge", span.getAttributes().get(Keys.TASK_NAME));
        assertEquals("task-1", span.getAttributes().get(Keys.TASK_ID));
        assertEquals(2, span.getAttributes().get(Keys.TASK_ATTEMPT));
        assertEquals("completed", span.getAttributes().get(Keys.OUTCOME));
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test
    void anOperationHasATraceOfItsOwn() throws Exception {
        tracing().operation(Contexts.operation(), "in", (ctx, input) -> "ok");
        SpanData span = only();
        assertEquals("actor.cart.add", span.getName());
        assertEquals(SpanId.getInvalid(), span.getParentSpanId());
        assertEquals("cart", span.getAttributes().get(Keys.ACTOR_NAME));
        assertEquals("maria", span.getAttributes().get(Keys.ACTOR_KEY));
        assertEquals("add", span.getAttributes().get(Keys.ACTOR_OPERATION));
    }

    @Test
    void whatIsNotSampledLeavesNoSpansOfTheTaskEither() throws Exception {
        var openTelemetry = openTelemetry(RunIdGenerator.create());
        var tracing = TracingInterceptor.create().openTelemetry(openTelemetry).sampleRatio(0);
        tracing.workflow(
                Contexts.workflow(Instant.now(), false, false), "in", (ctx, input) -> "ok");
        tracing.task(
                Contexts.task(1, false),
                "in",
                (ctx, input) -> {
                    openTelemetry.getTracer("own").spanBuilder("own").startSpan().end();
                    return "ok";
                });
        tracing.operation(Contexts.operation(), "in", (ctx, input) -> "ok");
        assertTrue(sent.getFinishedSpanItems().isEmpty());

        int sampled = 0;
        for (int i = 0; i < 1000; i++) {
            sampled += RunIds.of("run-" + i).sampled(0.25) ? 1 : 0;
        }
        assertTrue(sampled > 180 && sampled < 320, "sampled " + sampled);
        for (double wrong : new double[] {-0.1, 1.1, Double.NaN}) {
            assertThrows(IllegalArgumentException.class, () -> tracing.sampleRatio(wrong));
        }
    }
}
