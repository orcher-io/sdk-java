package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.internal.proto.host.MethodMetrics;
import io.orcher.internal.proto.host.WorkMetrics;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class WireMetricsTest {
    private static io.orcher.internal.proto.host.WireMetrics tasks(long n) {
        return io.orcher.internal.proto.host.WireMetrics.newBuilder()
                .setWork(WorkMetrics.newBuilder().setTasks(n))
                .build();
    }

    @Test
    void hasWhatTheHostMeasured() {
        var metrics =
                new WireMetrics(
                        io.orcher.internal.proto.host.WireMetrics.newBuilder()
                                .putMethods(
                                        "/a/B",
                                        MethodMetrics.newBuilder()
                                                .setCalls(6)
                                                .putStatusErrors(14, 2)
                                                .setTransportErrors(1)
                                                .setRetries(3)
                                                .addAllLatencyBuckets(List.of(4L, 1L, 1L))
                                                .setLatencyTotalUs(2_500)
                                                .build())
                                .setWork(
                                        WorkMetrics.newBuilder()
                                                .setActivations(1)
                                                .setActivationJournalEntries(2)
                                                .setWorkflowReports(3)
                                                .setWorkflowCommands(4)
                                                .setWorkflowFailures(5)
                                                .setTasks(6)
                                                .setTaskInputBytes(7)
                                                .setTaskReports(8)
                                                .setTaskResultBytes(9)
                                                .setTaskFailures(10))
                                .addAllLatencyBucketBoundsMs(List.of(5L, 1_000L))
                                .build());

        assertEquals(List.of(Duration.ofMillis(5), Duration.ofSeconds(1)), metrics.latencyBounds());
        var method = metrics.methods().get("/a/B");
        assertEquals(6, method.calls());
        assertEquals(Map.of(14, 2L), method.statusErrors());
        assertEquals(1, method.transportErrors());
        assertEquals(3, method.retries());
        assertEquals(List.of(4L, 1L, 1L), method.latencyBuckets());
        assertEquals(Duration.ofNanos(2_500_000), method.latencyTotal());
        var work = metrics.work();
        assertEquals(
                List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L),
                List.of(
                        work.activations(),
                        work.activationJournalEntries(),
                        work.workflowReports(),
                        work.workflowCommands(),
                        work.workflowFailures(),
                        work.tasks(),
                        work.taskInputBytes(),
                        work.taskReports(),
                        work.taskResultBytes(),
                        work.taskFailures()));
    }

    @Test
    void theLastValuesStay() {
        var now = new AtomicReference<>(tasks(1));
        var reader = new WireReader();
        assertTrue(reader.metrics().isEmpty(), "before the worker runs");

        reader.start(
                () -> {
                    if (now.get() == null) {
                        throw new InvalidProtocolBufferException("no answer");
                    }
                    return now.get();
                });
        assertEquals(1, reader.metrics().orElseThrow().work().tasks());
        now.set(tasks(2));
        assertEquals(2, reader.metrics().orElseThrow().work().tasks());
        now.set(null);
        assertEquals(2, reader.metrics().orElseThrow().work().tasks(), "without an answer");

        now.set(tasks(3));
        reader.stop();
        now.set(tasks(4));
        assertEquals(3, reader.metrics().orElseThrow().work().tasks(), "stopped");
    }

    @Workflow(name = "measured")
    static int measured(WorkflowContext ctx) {
        return ctx.executeTask(WireMetricsTest::failsOnce).await();
    }

    @Task(name = "fails-once", retryPolicy = @Retry(maxAttempts = 2, initialInterval = "10ms"))
    static int failsOnce(TaskContext ctx) {
        if (ctx.attempt() == 1) {
            throw new IllegalStateException("the first attempt fails");
        }
        return 1;
    }

    @ParameterizedTest
    @EnumSource(Transport.class)
    @Timeout(60)
    @EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
    void aWorkerMeasuresItsCalls(Transport transport) throws Exception {
        String server = System.getenv("ORCHER_TEST_SERVER");
        String queue = "java-" + UUID.randomUUID();
        var worker =
                Worker.builder()
                        .serverUrl(server)
                        .taskQueue(queue)
                        .transport(transport)
                        .definitions(WireMetricsTest.class)
                        .build();
        assertTrue(worker.wireMetrics().isEmpty(), "before it runs");

        Thread thread = Thread.ofVirtual().start(worker::run);
        WireMetrics running;
        try (var client = Client.connect(server)) {
            var start = StartWorkflowOptions.taskQueue(queue);
            assertEquals(1, client.startWorkflow(WireMetricsTest::measured, start).result());
            running = worker.wireMetrics().orElseThrow();
            assertEquals(2, running.work().tasks(), running::toString);
            assertTrue(running.work().activations() > 0, running::toString);
        } finally {
            worker.shutdown();
            thread.join();
        }

        var last = worker.wireMetrics().orElseThrow();
        assertEquals(2, last.work().tasks(), last::toString);
        assertEquals(2, last.work().taskReports(), last::toString);
        assertEquals(1, last.work().taskFailures(), last::toString);
        assertEquals(last.work().activations(), last.work().workflowReports(), last::toString);
        assertTrue(!last.methods().isEmpty(), last::toString);
        last.methods()
                .forEach(
                        (path, method) -> {
                            var before = running.methods().get(path);
                            assertTrue(before == null || before.calls() <= method.calls(), path);
                            assertEquals(
                                    last.latencyBounds().size() + 1,
                                    method.latencyBuckets().size(),
                                    path);
                        });
    }
}
