package io.orcher;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Runs a worker and a client against the engine at ORCHER_TEST_SERVER. */
@EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
class EngineTest {
    private static final Duration LIMIT = Duration.ofSeconds(60);

    record Order(String id, String email) {}

    static final class Counter {
        private final AtomicInteger calls = new AtomicInteger();

        @Task(name = "engine-count")
        int count(TaskContext ctx, int by) {
            return calls.addAndGet(by);
        }
    }

    @Task(name = "engine-send")
    static String send(TaskContext ctx, Order order) {
        ctx.recordUsage(120, 40).finishReason("stop").cost(0.0041, "USD");
        return "sent to " + order.email();
    }

    @Task(name = "engine-double")
    static int twice(TaskContext ctx, int n) {
        return 2 * n;
    }

    @Task(name = "engine-flaky", retryPolicy = @Retry(maxAttempts = 3, initialInterval = "100ms"))
    static int flaky(TaskContext ctx) throws IOException {
        if (!ctx.isRetry() || ctx.attempt() < 3) {
            throw new IOException("not yet");
        }
        return ctx.attempt();
    }

    @Task(name = "engine-decline")
    static void decline(TaskContext ctx) {
        throw new IllegalStateException(
                "charging", ApplicationException.nonRetryable("CardDeclined", "card declined"));
    }

    private static final BlockingQueue<Boolean> STOPPED = new LinkedBlockingQueue<>();

    @Task(name = "engine-waits", retry = 1, heartbeatTimeout = "3s")
    static void waits(TaskContext ctx) throws InterruptedException {
        try {
            Thread.sleep(Duration.ofMinutes(1));
        } finally {
            STOPPED.add(ctx.isCancelled());
        }
    }

    @Workflow(name = "engine-confirm")
    static String confirm(WorkflowContext ctx, Order order) {
        return ctx.executeTask(EngineTest::send, order)
                .header("tenant", "!")
                .rateLimit("email", 1)
                .priority(5)
                .await();
    }

    private static final AtomicInteger STEPS = new AtomicInteger();

    @Workflow(name = "engine-each")
    static List<Integer> each(WorkflowContext ctx, int n) {
        var first = ctx.executeTask(EngineTest::twice, n);
        var second = ctx.executeTask(EngineTest::twice, n + 1);
        var third =
                ctx.async(
                        () -> {
                            ctx.sleep(Duration.ofMillis(50));
                            return ctx.executeTask(EngineTest::twice, n + 2).await();
                        });
        ctx.execute("note", () -> STEPS.incrementAndGet());
        return List.of(second.await(), first.await(), third.await());
    }

    @Workflow(name = "engine-steady")
    static boolean steady(WorkflowContext ctx) {
        var start = ctx.time().now();
        String seen = ctx.random().uuid() + start;
        String recorded = ctx.execute("first", String.class, () -> seen);
        var before = ctx.time().now();
        ctx.sleep(Duration.ofMillis(10));
        var time = ctx.time();
        return time.now().isAfter(before)
                && time.startedAt().equals(start)
                && time.elapsed().equals(Duration.between(start, time.now()))
                && recorded.equals(seen);
    }

    @Workflow(name = "engine-failures")
    static List<String> failures(WorkflowContext ctx) {
        var seen = new ArrayList<String>();
        seen.add("" + ctx.executeTask(EngineTest::flaky).await());
        try {
            ctx.executeTask(EngineTest::decline).await();
        } catch (TaskFailedException e) {
            seen.add(e.errorType() + "/" + e.attempts() + "/" + e.code() + "/" + e.reason());
        }
        return seen;
    }

    @Workflow(name = "engine-fails")
    static void fails(WorkflowContext ctx) {
        throw new IllegalStateException("the workflow gave up");
    }

    @Workflow(name = "engine-cancelled")
    static String cancelled(WorkflowContext ctx, boolean cleanUp) {
        try {
            ctx.executeTask(EngineTest::waits).await();
            return "it ended";
        } catch (WorkflowCanceledException e) {
            if (!cleanUp) {
                throw e;
            }
            return "cleaned up " + ctx.executeTask(EngineTest::twice, 21).await();
        }
    }

    @Workflow(name = "engine-long")
    static int longHistory(WorkflowContext ctx, int steps) {
        int sum = 0;
        for (int i = 0; i < steps; i++) {
            if (ctx.executeTask(Counter::count, 1).await() > 0) {
                sum += i;
            }
        }
        return sum;
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 50})
    void onAnEngine(int liveRuns) throws Exception {
        String server = System.getenv("ORCHER_TEST_SERVER");
        String queue = "java-" + UUID.randomUUID();
        var worker =
                Worker.builder()
                        .serverUrl(server)
                        .taskQueue(queue)
                        .maxLiveRuns(liveRuns)
                        .definitions(EngineTest.class, Counter.class)
                        .build();
        worker.registerTaskInstance(new Counter());
        var problems = new ConcurrentLinkedQueue<Throwable>();
        Thread running =
                Thread.ofVirtual()
                        .uncaughtExceptionHandler((t, e) -> problems.add(e))
                        .start(worker::run);
        try (var client = Client.connect(server)) {
            var options = StartWorkflowOptions.taskQueue(queue);
            var order = new Order("1", "<a@b.c>");
            var confirmed = client.startWorkflow(EngineTest::confirm, order, options);
            var each = client.startWorkflow(EngineTest::each, 10, options);
            var steady = client.startWorkflow(EngineTest::steady, options);
            var failures = client.startWorkflow(EngineTest::failures, options);
            var fails = client.startWorkflow(EngineTest::fails, options);
            var longHistory = client.startWorkflow(EngineTest::longHistory, 60, options);
            assertAll(
                    () -> assertEquals("sent to <a@b.c>", confirmed.result(LIMIT)),
                    () -> assertEquals(List.of(22, 20, 24), each.result(LIMIT)),
                    () -> assertTrue(steady.result(LIMIT)),
                    () ->
                            assertEquals(
                                    List.of("3", "CardDeclined/1/APPLICATION/charging"),
                                    failures.result(LIMIT)),
                    () -> {
                        var failed =
                                assertThrows(WorkflowException.class, () -> fails.result(LIMIT));
                        assertEquals(ErrorCode.WORKFLOW_EXECUTION_FAILED, failed.code());
                        assertTrue(failed.getMessage().contains("gave up"), failed.getMessage());
                        assertEquals(WorkflowStatus.FAILED, fails.status());
                    },
                    () -> assertEquals(60 * 59 / 2, longHistory.result(LIMIT)));

            cancels(client, options);
            timeoutsAndIds(client, queue);
            many(client, options);
        } finally {
            worker.shutdown();
            running.join();
        }
        assertEquals(List.of(), List.copyOf(problems));
    }

    private static void cancels(Client client, StartWorkflowOptions options) throws Exception {
        for (boolean cleanUp : new boolean[] {true, false}) {
            var handle = client.startWorkflow(EngineTest::cancelled, cleanUp, options);
            Thread.sleep(1_000); // the task is running
            handle.cancel();
            if (cleanUp) {
                assertEquals("cleaned up 42", handle.result(LIMIT));
            } else {
                var cancelled = assertThrows(WorkflowException.class, () -> handle.result(LIMIT));
                assertEquals(ErrorCode.WORKFLOW_CANCELED, cancelled.code());
            }
            assertEquals(true, STOPPED.poll(10, TimeUnit.SECONDS), "the task was told to stop");
        }
    }

    private static void timeoutsAndIds(Client client, String queue) throws Exception {
        String id = UUID.randomUUID().toString();
        var options = StartWorkflowOptions.taskQueue("nobody-" + queue).workflowId(id);
        var order = new Order("", "");
        var handle = client.startWorkflow(EngineTest::confirm, order, options);
        var late = assertThrows(ClientException.class, () -> handle.result(Duration.ofMillis(300)));
        assertEquals(ErrorCode.TIMEOUT, late.code());

        var taken =
                assertThrows(
                        WorkflowException.class,
                        () -> client.startWorkflow(EngineTest::confirm, order, options));
        assertEquals(ErrorCode.WORKFLOW_ALREADY_EXISTS, taken.code());
        assertEquals(handle.runId(), taken.runId());

        // An interrupted thread stops waiting, and stays interrupted.
        var seen = new LinkedBlockingQueue<Object>();
        Thread waiting =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try {
                                        handle.result();
                                    } catch (ClientException e) {
                                        seen.add(e.code());
                                        seen.add(Thread.currentThread().isInterrupted());
                                    }
                                });
        Thread.sleep(100);
        waiting.interrupt();
        waiting.join();
        assertEquals(List.of(ErrorCode.INTERRUPTED, true), List.copyOf(seen));

        handle.terminate("the test is over");
        var none = client.getWorkflowHandle(String.class, UUID.randomUUID().toString());
        assertEquals(
                ErrorCode.WORKFLOW_NOT_FOUND,
                assertThrows(WorkflowException.class, () -> none.result(LIMIT)).code());
    }

    /** Many at once, each with its own answer. */
    private static void many(Client client, StartWorkflowOptions options) throws Exception {
        int workflows = 300;
        var wrong = new ConcurrentLinkedQueue<String>();
        var atOnce = new Semaphore(100);
        var threads = new ArrayList<Thread>();
        for (int i = 0; i < workflows; i++) {
            int n = i;
            threads.add(
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        atOnce.acquireUninterruptibly();
                                        try {
                                            var got =
                                                    client.startWorkflow(
                                                                    EngineTest::each, n, options)
                                                            .result(LIMIT);
                                            var want = List.of(2 * n + 2, 2 * n, 2 * n + 4);
                                            if (!want.equals(got)) {
                                                wrong.add(n + " gave " + got);
                                            }
                                        } catch (RuntimeException e) {
                                            wrong.add(n + " threw " + e);
                                        } finally {
                                            atOnce.release();
                                        }
                                    }));
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(List.of(), List.copyOf(wrong));
        assertFalse(threads.isEmpty());
    }
}
