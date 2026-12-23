package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.orcher.Action;
import io.orcher.ApplicationException;
import io.orcher.Future;
import io.orcher.RetryPolicy;
import io.orcher.StepFailedException;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.TaskFailedException;
import io.orcher.TypeOf;
import io.orcher.Workflow;
import io.orcher.WorkflowCanceledException;
import io.orcher.WorkflowContext;
import io.orcher.internal.proto.kernel.ActivationMode;
import io.orcher.internal.proto.kernel.Command;
import io.orcher.internal.proto.kernel.End;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.FailureCode;
import io.orcher.internal.proto.kernel.ProtocolErrorKind;
import io.orcher.internal.proto.kernel.QueryAsked;
import io.orcher.internal.proto.kernel.RunActivation;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WorkflowRunnerTest {
    /** Everything the workflows here do outside themselves. */
    private static final AtomicInteger RUNS = new AtomicInteger();

    record Nothing() {}

    @Task
    static String step(TaskContext ctx, String in) {
        return in;
    }

    @Workflow
    static List<String> parallel(WorkflowContext ctx, Nothing in) {
        Future<String> a = ctx.async(() -> line(ctx, "a"));
        Future<String> b = ctx.async(() -> line(ctx, "b"));
        return List.of(a.await(), b.await());
    }

    private static String line(WorkflowContext ctx, String name) {
        String first = ctx.executeTask(WorkflowRunnerTest::step, name).await();
        return ctx.executeTask(WorkflowRunnerTest::step, first + "2").await();
    }

    // Two lines of steps race. Whichever order their steps end in, a replay that is given
    // everything at once takes the steps in the order they first took.
    @Test
    void aReplayRepeatsTheOrderOfParallelSteps() {
        var live = new History(WorkflowRunnerTest::parallel, "{}");
        live.expect(true, "task-0 step", "task-1 step");
        live.complete("task-1", "\"b\""); // the second line goes first
        live.expect(true, "task-2 step");
        live.complete("task-0", "\"a\"");
        live.expect(true, "task-3 step");

        var replayed = new History(WorkflowRunnerTest::parallel, "{}");
        replayed.copy(live);
        replayed.expect(
                false, "task-0 step (known)", "task-1 step (known)", "task-2 step", "task-3 step");
        replayed.complete("task-3", "\"A\"");
        replayed.complete("task-2", "\"B\"");
        replayed.expect(
                false,
                "task-0 step (known)",
                "task-1 step (known)",
                "task-2 step (known)",
                "task-3 step (known)",
                "complete [\"A\",\"B\"]");
    }

    @Workflow
    static String waitsTwice(WorkflowContext ctx, Nothing in) {
        RUNS.incrementAndGet();
        ctx.sleep(Duration.ofSeconds(1));
        return ctx.executeTask(WorkflowRunnerTest::step, "x").await();
    }

    @Test
    void aHeldRunGoesOnWhereItWaited() {
        RUNS.set(0);
        var h = new History(WorkflowRunnerTest::waitsTwice, "{}");
        h.expect(true, "timer-0");
        h.fire("timer-0");
        h.expect(true, "task-1 step");
        h.complete("task-1", "\"y\"");

        // A worker that does not hold it says so, and is sent it whole.
        var other = new History(WorkflowRunnerTest::waitsTwice, "{}");
        assertEquals(
                ProtocolErrorKind.PROTOCOL_ERROR_KIND_RUN_NOT_HELD,
                other.runner.answer(h.activation(true).build()).getProtocolError().getKind());

        h.expect(true, "complete \"y\"");
        assertEquals(1, RUNS.get());
        assertEquals(0, h.runner.held());
    }

    private static final List<String> CLEANED = new ArrayList<>();

    @Workflow
    static String cleansUp(WorkflowContext ctx, Nothing in) {
        ctx.async(
                () -> {
                    try {
                        ctx.sleep(Duration.ofMinutes(1));
                    } finally {
                        CLEANED.add("branch");
                    }
                });
        try {
            ctx.sleep(Duration.ofHours(1));
        } catch (Exception e) {
            CLEANED.add("caught " + e);
        } finally {
            try {
                ctx.sleep(Duration.ofSeconds(1)); // waits while it is being dropped
            } finally {
                CLEANED.add("workflow");
            }
        }
        return "";
    }

    @Test
    void aDroppedRunEndsItsThreads() {
        CLEANED.clear();
        var h = new History(WorkflowRunnerTest::cleansUp, "{}");
        h.expect(true, "timer-0", "timer-1");
        assertEquals(1, h.runner.held());
        h.runner.answer(RunActivation.newBuilder().addReleaseRuns("r").build());
        assertEquals(0, h.runner.held());
        assertEquals(List.of("workflow", "branch"), CLEANED);
    }

    @Workflow
    static String cancelled(WorkflowContext ctx, Nothing in) {
        ctx.executeTask(WorkflowRunnerTest::step, "a").await();
        try {
            ctx.executeTask(WorkflowRunnerTest::step, "b").await();
            return "the second wait ended";
        } catch (WorkflowCanceledException e) {
            return ctx.executeTask(WorkflowRunnerTest::step, "cleanup").await()
                    + ctx.isCancelRequested();
        }
    }

    @Test
    void cancellationIsLearnedAtTheFirstWaitWithNoEarlierOutcome() {
        var before = new History(WorkflowRunnerTest::cancelled, "{}");
        before.expect(false, "task-0 step");
        before.complete("task-0", "\"a\"");
        before.cancel();
        before.expect(false, "task-0 step (known)", "task-2 step"); // the second is never sent
        before.complete("task-2", "\"done \"");
        before.expect(
                false, "task-0 step (known)", "task-2 step (known)", "complete \"done true\"");

        var during = new History(WorkflowRunnerTest::cancelled, "{}");
        during.expect(false, "task-0 step");
        during.complete("task-0", "\"a\"");
        during.expect(false, "task-0 step (known)", "task-1 step");
        during.cancel();
        during.complete("task-1", "\"b\""); // too late
        during.expect(false, "task-0 step (known)", "task-1 step (known)", "task-2 step");
    }

    @Workflow
    static Nothing throwsCancellation(WorkflowContext ctx, Nothing in) throws IOException {
        try {
            ctx.sleep(Duration.ofHours(1));
        } catch (WorkflowCanceledException e) {
            throw new IOException("sleeping", e);
        }
        return in;
    }

    @Test
    void aWorkflowThatThrowsTheCancellationIsCancelled() {
        var h = new History(WorkflowRunnerTest::throwsCancellation, "{}");
        h.expect(true, "timer-0");
        h.cancel();
        h.expect(true, "cancelled");
    }

    @Workflow
    static String records(WorkflowContext ctx, boolean fails) {
        String seen;
        try {
            seen =
                    ""
                            + ctx.execute(
                                    "read",
                                    Integer.class,
                                    () -> {
                                        RUNS.incrementAndGet();
                                        if (fails) {
                                            throw new ApplicationException("Odd", "odd");
                                        }
                                        return 42;
                                    });
        } catch (StepFailedException e) {
            seen = e.getMessage() + " " + e.errorType();
        }
        ctx.sleep(Duration.ofSeconds(1));
        return seen;
    }

    @Test
    void aStepRunsOnce() {
        String[][] cases = {
            {"false", "complete \"42\""},
            {"true", "complete \"step \\\"read\\\" failed: odd Odd\""},
        };
        for (String[] c : cases) {
            RUNS.set(0);
            var h = new History(WorkflowRunnerTest::records, c[0]);
            h.expect(false, "value-0", "timer-1");
            h.fire("timer-1");
            h.expect(false, "value-0 (known)", "timer-1 (known)", c[1]);
            assertEquals(1, RUNS.get());
            assertEquals(1, h.checkpoints.size());
            assertEquals(1, h.checkpoints.get(0).getCommands().getCommandsCount());
        }

        // A release check runs no step that its history does not hold.
        RUNS.set(0);
        var h = new History(WorkflowRunnerTest::records, "false");
        var answer =
                h.runner.answer(
                        h.activation(false).setMode(ActivationMode.ACTIVATION_MODE_VERIFY).build());
        assertEquals(0, answer.getCommands().getCommandsCount());
        assertEquals(0, RUNS.get());
    }

    @Workflow
    static String usesContextInStep(WorkflowContext ctx, Nothing in) {
        ctx.execute("bad", () -> ctx.sleep(Duration.ofSeconds(1)));
        return "";
    }

    @Test
    void aStepCannotUseTheContext() {
        var h = new History(WorkflowRunnerTest::usesContextInStep, "{}");
        String failure = h.next(false).get(1);
        assertTrue(failure.contains("can't use the workflow's context"), failure);
    }

    @Workflow
    static Nothing throwsLate(WorkflowContext ctx, Nothing in) {
        ctx.executeTask(WorkflowRunnerTest::step, "a");
        throw new AssertionError("oh no");
    }

    @Workflow
    static Nothing throwsBeside(WorkflowContext ctx, Nothing in) {
        Action fails =
                () -> {
                    throw new IOException("oh no");
                };
        ctx.async(fails).await();
        return in;
    }

    @Workflow
    static int takesNumber(WorkflowContext ctx, int n) {
        return n;
    }

    @Test
    void codeThatFails() {
        new History(WorkflowRunnerTest::throwsLate, "{}")
                .expect(false, "task-0 step", "fail oh no");
        new History(WorkflowRunnerTest::throwsBeside, "{}")
                .expect(false, "fail java.io.IOException: oh no");

        var h = new History(WorkflowRunnerTest::takesNumber, "\"text\"");
        Failure failure = h.runner.answer(h.activation(false).build()).getWorkflowFailed();
        assertTrue(failure.getNonRetryable());
        assertTrue(failure.getMessage().contains("workflow \"takesNumber\""), failure.getMessage());
    }

    private static CountDownLatch block;

    @Workflow
    static String blocks(WorkflowContext ctx, Nothing in) {
        ctx.execute("slow", () -> Thread.sleep(150)); // time in a step does not count
        while (true) {
            try {
                block.await();
                break;
            } catch (InterruptedException e) {
                // It is told to end, and does not.
            }
        }
        RUNS.incrementAndGet();
        ctx.sleep(Duration.ofSeconds(1));
        RUNS.incrementAndGet();
        return "";
    }

    @Test
    void aBlockedWorkflowIsReported() throws InterruptedException {
        RUNS.set(0);
        block = new CountDownLatch(1);
        var h = new History(WorkflowRunnerTest::blocks, "{}", Duration.ofMillis(100));
        long began = System.nanoTime();
        var answer = h.runner.answer(h.activation(true).build());
        long took = (System.nanoTime() - began) / 1_000_000;
        assertTrue(
                answer.getProtocolError().getMessage().contains("workflow \"blocks\" ran for"),
                answer.toString());
        assertTrue(took >= 250, "it was given up on after " + took + " ms");
        assertEquals(0, h.runner.held());

        // Its code ends where it next uses the context.
        block.countDown();
        Thread.sleep(200);
        assertEquals(1, RUNS.get());
    }

    @Workflow
    static String leaksContext(WorkflowContext ctx, Nothing in) throws InterruptedException {
        var refused = new AtomicInteger();
        for (Runnable use :
                List.<Runnable>of(
                        () -> ctx.executeTask(WorkflowRunnerTest::step, "a"),
                        () -> ctx.sleep(Duration.ofSeconds(1)),
                        () -> ctx.async(() -> 1),
                        () -> ctx.setState("a", 1))) {
            var thread =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try {
                                            use.run();
                                        } catch (IllegalStateException e) {
                                            refused.incrementAndGet();
                                        }
                                    });
            thread.join();
        }
        return refused + " refused";
    }

    @Test
    void anotherThreadCannotUseTheContext() {
        new History(WorkflowRunnerTest::leaksContext, "{}").expect(false, "complete \"4 refused\"");
    }

    @Task(timeout = "1m", heartbeatTimeout = "10s", priority = 2, retry = 5)
    static int declared(TaskContext ctx, int n) {
        return n;
    }

    @Workflow
    static List<String> options(WorkflowContext ctx, Nothing in) {
        ctx.executeTask(WorkflowRunnerTest::declared, 1);
        ctx.executeTask(WorkflowRunnerTest::declared, 1)
                .priority(9)
                .timeout(Duration.ofSeconds(1))
                .heartbeatTimeout(Duration.ofSeconds(2))
                .queueTimeout(Duration.ofSeconds(3))
                .rateLimit("openai/gpt-4o", 100)
                .header("tenant", "a")
                .retryPolicy(
                        RetryPolicy.maxAttempts(RetryPolicy.UNLIMITED)
                                .nonRetryableErrorTypes("Declined"));
        var seen = new ArrayList<String>();
        var third = ctx.executeTask(WorkflowRunnerTest::declared, 1);
        try {
            third.rateLimit("", 1);
        } catch (IllegalArgumentException e) {
            seen.add(e.getMessage());
        }
        var late = ctx.executeTask(WorkflowRunnerTest::declared, 1);
        ctx.sleep(Duration.ofSeconds(1));
        try {
            late.priority(1);
        } catch (IllegalStateException e) {
            seen.add(e.getMessage());
        }
        return seen;
    }

    @Test
    void taskOptions() {
        var h = new History(WorkflowRunnerTest::options, "{}");
        List<Command> calls =
                h.runner.answer(h.activation(false).build()).getCommands().getCommandsList();
        assertEquals(
                List.of("task-0", "task-1", "task-3", "timer-4"),
                calls.stream().map(Command::getStepId).toList(),
                "the call whose option was refused is not made");

        var first = calls.get(0).getRunTask();
        assertEquals(2, first.getPriority());
        assertEquals(60, first.getAttemptTimeout().getSeconds());
        assertEquals(10, first.getHeartbeatTimeout().getSeconds());
        assertEquals(5, first.getRetryPolicy().getMaxAttempts());
        assertEquals(1, first.getRetryPolicy().getFirstDelay().getSeconds());
        assertEquals(60, first.getRetryPolicy().getMaxDelay().getSeconds());
        assertFalse(first.hasQueueTimeout());

        var second = calls.get(1).getRunTask();
        assertEquals(9, second.getPriority());
        assertEquals(1, second.getAttemptTimeout().getSeconds());
        assertEquals(2, second.getHeartbeatTimeout().getSeconds());
        assertEquals(3, second.getQueueTimeout().getSeconds());
        assertEquals("openai/gpt-4o", second.getRateLimit().getKey());
        assertEquals(100, second.getRateLimit().getCost());
        assertEquals("\"a\"", second.getHeadersOrThrow("tenant").getData().toStringUtf8());
        assertEquals(0, second.getRetryPolicy().getMaxAttempts());
        assertEquals(List.of("Declined"), second.getRetryPolicy().getNeverRetryTypesList());

        h.record("task-0", "task-1", "task-3", "timer-4");
        h.fire("timer-4");
        String last = h.next(false).getLast();
        assertEquals(
                "complete [\"task \\\"declared\\\": a rate limit needs a key\","
                        + "\"task \\\"declared\\\": priority was set after the task was sent;"
                        + " chain options onto executeTask\"]",
                last);
    }

    @Workflow
    static String seesFailure(WorkflowContext ctx, Nothing in) {
        try {
            return ctx.executeTask(WorkflowRunnerTest::step, "a").await();
        } catch (TaskFailedException e) {
            return String.join(
                    "/", e.taskType(), "" + e.attempts(), e.reason(), e.errorType(), "" + e.code());
        }
    }

    @Test
    void aFailedTaskSaysWhy() {
        var declined = new History(WorkflowRunnerTest::seesFailure, "{}");
        declined.fail(
                "task-0",
                End.END_FAILED,
                Failure.newBuilder()
                        .setMessage("no")
                        .setErrorType("Declined")
                        .setCode(FailureCode.FAILURE_CODE_APPLICATION));
        declined.expect(
                false, "task-0 step (known)", "complete \"step/3/no/Declined/APPLICATION\"");

        var slow = new History(WorkflowRunnerTest::seesFailure, "{}");
        slow.fail("task-0", End.END_TIMED_OUT, Failure.newBuilder().setMessage("late"));
        slow.expect(false, "task-0 step (known)", "complete \"step/3/late//TIMED_OUT\"");
    }

    @Workflow
    static List<Object> keepsState(WorkflowContext ctx, Nothing in) {
        var names = new ArrayList<>(List.of("a"));
        ctx.setState("names", names);
        names.add("b"); // too late
        long before = ctx.time().now().getEpochSecond();
        ctx.sleep(Duration.ofSeconds(1));
        return List.of(
                ctx.getState("names", new TypeOf<List<String>>() {}).orElseThrow(),
                ctx.getState("none", String.class).isPresent(),
                before,
                ctx.time().now().getEpochSecond());
    }

    @Test
    void stateAndTime() {
        var h = new History(WorkflowRunnerTest::keepsState, "{}");
        h.expect(false, "timer-0");
        h.fire("timer-0");
        h.expect(false, "timer-0 (known)", "complete [[\"a\"],false,1,2]");
    }

    private static final List<Boolean> REPLAYING = new ArrayList<>();

    @Workflow
    static String replaying(WorkflowContext ctx, Nothing in) {
        REPLAYING.clear();
        for (int i = 0; i < 3; i++) {
            REPLAYING.add(ctx.isReplaying());
            ctx.sleep(Duration.ofSeconds(1));
        }
        return "";
    }

    @Test
    void isReplaying() {
        var h = new History(WorkflowRunnerTest::replaying, "{}");
        h.next(false);
        assertEquals(List.of(false), REPLAYING);
        h.fire("timer-0");
        h.replayed();
        h.fire("timer-1");
        h.next(false);
        assertEquals(List.of(true, true, false), REPLAYING);
    }

    @Test
    void aQueryWithNoHandlerIsAnswered() {
        var h = new History(WorkflowRunnerTest::waitsTwice, "{}");
        var answer =
                h.runner.answer(
                        h.activation(false)
                                .addQueries(QueryAsked.newBuilder().setQueryId("1").setName("q"))
                                .build());
        assertEquals(
                "workflow \"waitsTwice\" has no handler for the query \"q\"",
                answer.getQueries(0).getFailure().getMessage());
    }
}
