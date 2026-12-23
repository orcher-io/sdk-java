package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.ByteString;
import io.orcher.ApplicationException;
import io.orcher.RateLimitedException;
import io.orcher.Task;
import io.orcher.TaskCanceledException;
import io.orcher.TaskContext;
import io.orcher.TaskRef;
import io.orcher.internal.proto.host.StreamAppend;
import io.orcher.internal.proto.host.StreamAppended;
import io.orcher.internal.proto.host.TaskAssignment;
import io.orcher.internal.proto.host.TaskHeartbeat;
import io.orcher.internal.proto.host.TaskOutcome;
import io.orcher.internal.proto.host.TaskUsage;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.FailureCode;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

class TaskRunnerTest {
    /** Plays the worker's host. */
    static final class FakeHost implements TaskRunner.Reports {
        final List<TaskHeartbeat> heartbeats = new ArrayList<>();
        final List<StreamAppend> appends = new ArrayList<>();
        final CountDownLatch cancel = new CountDownLatch(1);
        boolean cancelOnHeartbeat;

        @Override
        public boolean awaitTaskCancelled(byte[] token) throws InterruptedException {
            cancel.await();
            return true;
        }

        @Override
        public StreamAppended appendStream(StreamAppend append) {
            appends.add(append);
            return StreamAppended.newBuilder().addOffsets(7).setCancelRequested(true).build();
        }

        @Override
        public boolean heartbeat(TaskHeartbeat heartbeat) {
            heartbeats.add(heartbeat);
            return cancelOnHeartbeat;
        }
    }

    private final FakeHost host = new FakeHost();
    private final Registry registry = History.REGISTRY;
    private final TaskRunner runner =
            new TaskRunner(
                    registry.tasks().stream().filter(d -> d.owner == TaskRunnerTest.class).toList(),
                    Map.of("onObject", new TaskRunnerTest.Holder("db")),
                    new Codec(Codec.DEFAULT_MAPPER),
                    List.of(),
                    host);

    private TaskOutcome run(String task, String input, Duration timeout) {
        var assignment =
                TaskAssignment.newBuilder()
                        .setToken(ByteString.copyFromUtf8("t"))
                        .setTaskType(task)
                        .addInput(History.json(input));
        if (timeout != null) {
            assignment.setAttemptTimeout(Times.of(timeout));
        }
        TaskOutcome outcome = runner.run(assignment.build());
        assertFalse(Thread.currentThread().isInterrupted(), "its thread can report the outcome");
        assertEquals("t", outcome.getToken().toStringUtf8());
        return outcome;
    }

    @Task
    static String usage(TaskContext ctx) {
        ctx.recordUsage(100, 20).finishReason("length").cost(0.0041, "USD");
        ctx.recordUsage(20, 5).finishReason("stop").cost(1, "USD");
        ctx.recordRateLimitUse(145);
        return "ok";
    }

    @Test
    void aTaskReportsWhatItUsed() {
        TaskOutcome outcome = run("usage", "null", null);
        assertEquals(
                TaskUsage.newBuilder()
                        .setInputTokens(120)
                        .setOutputTokens(25)
                        .setFinishReason("stop")
                        .setCostMicros(1_004_100)
                        .setCurrency("USD")
                        .build(),
                outcome.getUsage());
        assertEquals(145, outcome.getRateLimitUsedCost());
        assertEquals("\"ok\"", outcome.getValue().getData().toStringUtf8());
    }

    @Task
    static void badUsage(TaskContext ctx, int which) {
        var record = ctx.recordUsage(1, 1);
        switch (which) {
            case 0 -> record.cost(1, "usd");
            case 1 -> record.cost(-1, "USD");
            case 2 -> record.cost(1, "USD").cost(1, "EUR");
            case 3 -> record.finishReason("x".repeat(129));
            case 4 -> record.cost(Double.NaN, "USD");
            case 5 -> record.cost(1e300, "USD");
            default -> ctx.recordUsage(-1, 1);
        }
    }

    @Test
    void usageThatIsNotValidFailsForGood() {
        for (int which = 0; which <= 6; which++) {
            Failure failure = run("badUsage", "" + which, null).getFailure();
            assertEquals("InvalidUsage", failure.getErrorType(), "" + which);
            assertTrue(failure.getNonRetryable());
        }
    }

    @Task
    static void costs(TaskContext ctx, double amount) {
        ctx.recordUsage(1, 1).cost(amount, "USD");
    }

    @Test
    void costsAreExactToAMillionth() {
        Map.of(
                        0.0041, 4100L,
                        1.0, 1_000_000L,
                        0.1, 100_000L,
                        1e-7, 0L,
                        0.0000005, 0L,
                        0.0000015, 2L,
                        0.00000051, 1L,
                        123456.789012, 123456789012L)
                .forEach(
                        (amount, micros) ->
                                assertEquals(
                                        micros,
                                        run("costs", "" + amount, null).getUsage().getCostMicros(),
                                        "" + amount));
    }

    @Task
    static void fails(TaskContext ctx, int how) throws Exception {
        switch (how) {
            case 0 -> throw new IOException("plain");
            case 1 -> throw new IOException(ApplicationException.nonRetryable("Declined", "no"));
            case 2 -> throw new RateLimitedException(Duration.ofSeconds(7), "slow down");
            case 3 -> throw new StackOverflowError();
            default -> {}
        }
    }

    @Test
    void howATaskFails() {
        Failure plain = run("fails", "0", null).getFailure();
        assertEquals("plain", plain.getMessage());
        assertEquals("", plain.getErrorType());
        assertFalse(plain.getNonRetryable());

        Failure declined = run("fails", "1", null).getFailure();
        assertEquals("Declined", declined.getErrorType());
        assertTrue(declined.getNonRetryable());

        assertEquals(7, run("fails", "2", null).getRateLimitedFor().getSeconds());
        assertEquals(
                "java.lang.StackOverflowError", run("fails", "3", null).getFailure().getMessage());

        Failure input = run("fails", "\"text\"", null).getFailure();
        assertEquals("InvalidInput", input.getErrorType());
        assertTrue(input.getNonRetryable());

        assertEquals("null", run("fails", "4", null).getValue().getData().toStringUtf8());
        assertEquals(
                "this worker has no task \"none\"",
                run("none", "4", null).getFailure().getMessage());
    }

    @Task
    static void waits(TaskContext ctx) throws InterruptedException {
        Thread.sleep(Duration.ofMinutes(1));
    }

    @Test
    void aTaskIsToldToStop() {
        Failure late = run("waits", "null", Duration.ofMillis(20)).getFailure();
        assertEquals(FailureCode.FAILURE_CODE_TIMED_OUT, late.getCode());
        assertFalse(late.getNonRetryable());
        assertTrue(late.getMessage().contains("timeout of PT0.02S"), late.getMessage());

        host.cancel.countDown();
        Failure cancelled = run("waits", "null", null).getFailure();
        assertEquals(FailureCode.FAILURE_CODE_CANCELLED, cancelled.getCode());
        assertEquals("Cancelled", cancelled.getErrorType());
        assertTrue(cancelled.getNonRetryable());
    }

    @Test
    void aStoppingWorkerStopsItsTasks() {
        runner.stopAll();
        Failure stopped = run("waits", "null", null).getFailure();
        assertEquals(FailureCode.FAILURE_CODE_APPLICATION, stopped.getCode());
        assertFalse(stopped.getNonRetryable(), "another worker runs it again");
    }

    @Task
    static void heartbeats(TaskContext ctx) {
        ctx.heartbeat(Map.of("done", 3));
        assertFalse(ctx.isCancelled());
        ctx.heartbeat();
    }

    @Task
    static void stoppedByHeartbeat(TaskContext ctx) {
        assertThrows(TaskCanceledException.class, ctx::heartbeat);
        assertTrue(ctx.isCancelled());
        ctx.heartbeat();
    }

    @Test
    void aHeartbeatCanStopATask() {
        assertTrue(run("heartbeats", "null", null).hasValue());
        assertEquals(2, host.heartbeats.size());
        assertEquals("t", host.heartbeats.get(0).getToken().toStringUtf8());
        assertEquals("{\"done\":3}", host.heartbeats.get(0).getDetails().getData().toStringUtf8());

        host.cancelOnHeartbeat = true;
        assertEquals(
                FailureCode.FAILURE_CODE_CANCELLED,
                run("stoppedByHeartbeat", "null", null).getFailure().getCode());
        assertEquals(3, host.heartbeats.size(), "the second is not sent");
    }

    @Task
    static long streams(TaskContext ctx) {
        assertThrows(IllegalArgumentException.class, () -> ctx.stream(" "));
        long offset = ctx.stream("tokens").write("Good");
        assertTrue(ctx.isCancelled(), "the engine asked it to stop");
        return offset;
    }

    @Test
    void aTaskWritesAStream() {
        assertEquals("7", run("streams", "null", null).getValue().getData().toStringUtf8());
        assertEquals("t", host.appends.get(0).getTaskToken().toStringUtf8());
        var chunk = host.appends.get(0).getChunks(0);
        assertEquals(
                "tokens \"Good\"",
                chunk.getStream() + " " + chunk.getData().getData().toStringUtf8());
    }

    static class Holder {
        private final String held;

        Holder(String held) {
            this.held = held;
        }

        @Task
        String onObject(TaskContext ctx, String in) {
            return in + " in " + held;
        }
    }

    static final class Inherits extends Holder {
        Inherits() {
            super("");
        }
    }

    interface Elsewhere {
        @Task(name = "elsewhere-task")
        String away(TaskContext ctx, String in);
    }

    static String unmarked(TaskContext ctx, String in) {
        return in;
    }

    private Registry.TaskDefinition task(TaskRef.Function<String, String> task) {
        return registry.task(task);
    }

    private <T> Registry.TaskDefinition method(TaskRef.Method<T, String, String> task) {
        return registry.task(task);
    }

    @Test
    void whatAReferenceNames() {
        assertEquals("onObject", method(Holder::onObject).name);
        assertEquals("onObject", method(Inherits::onObject).name);
        assertEquals("elsewhere-task", method(Elsewhere::away).name);
        assertFalse(method(Elsewhere::away).runsHere());

        var unmarked =
                assertThrows(IllegalArgumentException.class, () -> task(TaskRunnerTest::unmarked));
        assertEquals(
                "io.orcher.internal.TaskRunnerTest::unmarked is not marked @Task",
                unmarked.getMessage());
        var lambda = assertThrows(IllegalArgumentException.class, () -> task((ctx, in) -> in));
        assertTrue(lambda.getMessage().startsWith("a lambda names no task"), lambda.getMessage());
        var holder = new Holder("");
        var object = assertThrows(IllegalArgumentException.class, () -> task(holder::onObject));
        assertTrue(
                object.getMessage().contains("TaskRunnerTest.Holder::onObject"),
                object.getMessage());
    }
}
