package io.orcher.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.orcher.ApplicationException;
import io.orcher.ChildWorkflowFailedException;
import io.orcher.ErrorCode;
import io.orcher.OrcherException;
import io.orcher.OrphanPolicy;
import io.orcher.Query;
import io.orcher.RetryPolicy;
import io.orcher.StartWorkflowOptions;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.TypeOf;
import io.orcher.Update;
import io.orcher.Workflow;
import io.orcher.WorkflowCanceledException;
import io.orcher.WorkflowContext;
import io.orcher.WorkflowException;
import io.orcher.WorkflowIdReusePolicy;
import io.orcher.WorkflowStatus;
import io.orcher.WorkflowTime;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TestWorkflowEnvironmentTest {
    private static final Duration HOUR = Duration.ofHours(1);

    private final TestWorkflowEnvironment env = new TestWorkflowEnvironment();

    interface Elsewhere {
        @Task
        String charge(TaskContext ctx, int cents);

        @Workflow
        int distant(WorkflowContext ctx, int n);

        @Query
        List<String> items(WorkflowContext ctx);

        @Update
        int add(WorkflowContext ctx, String item);
    }

    @Workflow
    static String order(WorkflowContext ctx, int cents) {
        return ctx.executeTask(Elsewhere::charge, cents)
                .retryPolicy(
                        RetryPolicy.maxAttempts(3)
                                .initialInterval(Duration.ofMinutes(1))
                                .maxInterval(HOUR)
                                .backoffCoefficient(2)
                                .nonRetryableErrorTypes("Declined"))
                .await();
    }

    private static String failure(org.junit.jupiter.api.function.Executable code) {
        return assertThrows(RuntimeException.class, code).getMessage();
    }

    private static ErrorCode code(org.junit.jupiter.api.function.Executable code) {
        return assertThrows(WorkflowException.class, code).code();
    }

    @Test
    void retriesUseTheTestClock() {
        Instant start = env.currentTime();
        int[] calls = {0};
        var charge =
                env.mockTask(Elsewhere::charge)
                        .withFn(
                                cents -> {
                                    if (++calls[0] < 3) {
                                        throw new IOException("busy");
                                    }
                                    return "paid " + cents;
                                });
        assertEquals("paid 5", env.executeWorkflow(TestWorkflowEnvironmentTest::order, 5));
        assertEquals(3, charge.callCount());
        assertEquals(List.of(5, 5, 5), charge.calls());
        assertEquals(Duration.ofMinutes(3), Duration.between(start, env.currentTime()));
    }

    private void fails(String want, int calls) {
        String message = failure(() -> env.executeWorkflow(TestWorkflowEnvironmentTest::order, 5));
        assertTrue(message.contains(want), message);
        assertEquals(calls, env.mockTask(Elsewhere::charge).callCount());
    }

    @Test
    void aTaskWithNoMockFails() {
        fails("task \"charge\" has no mock", 0);
    }

    @Test
    void everyAttemptFails() {
        env.mockTask(Elsewhere::charge).failsWith(new IOException("busy"));
        fails("busy", 3);
    }

    @Test
    void aTypeToStopAt() {
        env.mockTask(Elsewhere::charge).failsWith(new ApplicationException("Declined", "no"));
        fails("no", 1);
    }

    @Test
    void pastASequence() {
        env.mockTask(Elsewhere::charge).returnsSequence("one");
        assertEquals("one", env.executeWorkflow(TestWorkflowEnvironmentTest::order, 5));
        fails("has 1 values", 2);
    }

    @Workflow
    static Duration week(WorkflowContext ctx) {
        Instant from = ctx.time().now();
        ctx.sleep(Duration.ofDays(7));
        return Duration.between(from, ctx.time().now());
    }

    @Test
    void timePasses() {
        assertEquals(Duration.ofDays(7), env.executeWorkflow(TestWorkflowEnvironmentTest::week));
        env.setCurrentTime(Instant.EPOCH);
        var run = env.startWorkflow(TestWorkflowEnvironmentTest::week);
        env.advanceTime(Duration.ofDays(6));
        assertEquals(WorkflowStatus.RUNNING, run.status());
        env.advanceTime(Duration.ofDays(1));
        assertEquals(WorkflowStatus.COMPLETED, run.status());
        assertEquals(Instant.EPOCH.plus(Duration.ofDays(7)), env.currentTime());
    }

    /** Reads the clock at its start and after each wait. */
    @Workflow
    static List<String> clock(WorkflowContext ctx, boolean restart) {
        var seen = new ArrayList<String>();
        seen.add(read(ctx.time()));
        ctx.sleep(Duration.ofHours(1));
        seen.add(read(ctx.time()));
        if (restart) {
            throw ctx.restartFresh(false);
        }
        ctx.sleep(Duration.ofMinutes(30));
        seen.add(read(ctx.time()));
        return seen;
    }

    private static String read(WorkflowTime time) {
        return time.startedAt() + " " + time.now() + " " + time.elapsed();
    }

    @Test
    void elapsedTimeIsSinceTheRunsStart() {
        var want =
                List.of(
                        "2027-01-01T00:00:00Z 2027-01-01T00:00:00Z PT0S",
                        "2027-01-01T00:00:00Z 2027-01-01T01:00:00Z PT1H",
                        "2027-01-01T00:00:00Z 2027-01-01T01:30:00Z PT1H30M");
        env.setCurrentTime(Instant.parse("2027-01-01T00:00:00Z"));
        assertEquals(want, env.executeWorkflow(TestWorkflowEnvironmentTest::clock, false));

        var another = new TestWorkflowEnvironment();
        another.setCurrentTime(Instant.parse("2026-12-31T23:00:00Z"));
        assertEquals(want, another.executeWorkflow(TestWorkflowEnvironmentTest::clock, true));
    }

    @Workflow
    static String cart(WorkflowContext ctx) {
        var held = new ArrayList<String>();
        ctx.registerQueryHandler(Elsewhere::items, () -> held);
        ctx.registerUpdateHandler(
                Elsewhere::add,
                item -> {
                    if (item.isEmpty()) {
                        throw new IllegalArgumentException("an item needs a name");
                    }
                    held.add(item);
                    ctx.setState("held", held);
                    return held.size();
                });
        String address = ctx.waitForEvent("checkout", String.class);
        return held + " to " + address;
    }

    @Test
    void eventsQueriesAndUpdates() {
        var run = env.startWorkflow(TestWorkflowEnvironmentTest::cart);
        assertEquals(1, run.update(Elsewhere::add, "tea"));
        assertEquals(2, run.update(Elsewhere::add, "milk"));
        assertTrue(failure(() -> run.update(Elsewhere::add, "")).contains("an item needs a name"));
        assertEquals(List.of("tea", "milk"), run.query(Elsewhere::items));
        assertEquals(
                List.of("tea", "milk"),
                run.getState("held", new TypeOf<List<String>>() {}).orElseThrow());
        assertTrue(failure(run::result).contains("waits for the event \"checkout\""));
        run.sendEvent("checkout", "Oslo");
        assertEquals("[tea, milk] to Oslo", run.result());
        assertEquals(List.of("tea", "milk"), run.query(Elsewhere::items));
        assertTrue(failure(() -> run.sendEvent("checkout", "x")).contains("has ended"));
        assertTrue(failure(() -> run.update(Elsewhere::add, "x")).contains("has ended"));
    }

    @Workflow
    static int twice(WorkflowContext ctx, int n) {
        if (n < 0) {
            throw ApplicationException.nonRetryable("Negative", "it is negative");
        }
        ctx.sleep(HOUR);
        return 2 * n;
    }

    @Workflow
    static String waits(WorkflowContext ctx) {
        return ctx.waitForEvent("go", String.class);
    }

    @Workflow
    static String parent(WorkflowContext ctx, int n) {
        int doubled = ctx.executeChildWorkflow(TestWorkflowEnvironmentTest::twice, n).await();
        var child =
                ctx.startChildWorkflow(TestWorkflowEnvironmentTest::waits)
                        .workflowId("the-child")
                        .handle();
        child.sendEvent("go", "went");
        String said = child.result();
        return doubled + said + ctx.executeChildWorkflow(Elsewhere::distant, doubled).await();
    }

    @Test
    void children() {
        var distant = env.mockChildWorkflow(Elsewhere::distant).after(HOUR).returns(9);
        Instant start = env.currentTime();
        assertEquals("4went9", env.executeWorkflow(TestWorkflowEnvironmentTest::parent, 2));
        assertEquals(Duration.ofHours(2), Duration.between(start, env.currentTime()));
        assertEquals(List.of(4), distant.calls());
        assertTrue(
                failure(() -> env.executeWorkflow(TestWorkflowEnvironmentTest::parent, -1))
                        .contains("it is negative"));
        var other = new TestWorkflowEnvironment();
        assertTrue(
                failure(() -> other.executeWorkflow(TestWorkflowEnvironmentTest::parent, 2))
                        .contains("has no code here and no mock"));
    }

    @Workflow
    static String leaves(WorkflowContext ctx, OrphanPolicy policy) {
        ctx.startChildWorkflow(TestWorkflowEnvironmentTest::waits)
                .workflowId("left")
                .orphanPolicy(policy)
                .handle();
        return "left";
    }

    @Test
    void whatBecomesOfAChildLeftBehind() {
        for (OrphanPolicy policy : OrphanPolicy.values()) {
            var env = new TestWorkflowEnvironment();
            env.executeWorkflow(TestWorkflowEnvironmentTest::leaves, policy);
            assertEquals(
                    switch (policy) {
                        case ABANDON -> WorkflowStatus.RUNNING;
                        case TERMINATE -> WorkflowStatus.TERMINATED;
                        default -> WorkflowStatus.CANCELLED;
                    },
                    new TestWorkflowHandle<String>(env, "left", String.class).status(),
                    policy.toString());
        }
    }

    @Workflow
    static String retried(WorkflowContext ctx) {
        ctx.registerUpdateHandler(Elsewhere::add, item -> 1);
        if (ctx.attempt() == 1) {
            throw new IllegalStateException("not yet");
        }
        return ctx.waitForEvent("go", String.class);
    }

    private static TestWorkflowHandle<String> between(
            TestWorkflowEnvironment env, Duration timeout) {
        var options =
                StartWorkflowOptions.taskQueue("q")
                        .retryPolicy(
                                RetryPolicy.defaults().initialInterval(HOUR).maxInterval(HOUR));
        if (timeout != null) {
            options = options.workflowExecutionTimeout(timeout);
        }
        var run = env.startWorkflow(TestWorkflowEnvironmentTest::retried, options);
        assertEquals(WorkflowStatus.RUNNING, run.status());
        return run;
    }

    @Test
    void betweenAttempts() {
        Instant start = env.currentTime();
        var run = between(env, null);
        assertTrue(
                failure(() -> run.update(Elsewhere::add, "tea")).contains("waits to be retried"));
        run.sendEvent("go", "went");
        assertEquals("went", run.result());
        assertEquals(HOUR, Duration.between(start, env.currentTime()));

        var terminated = between(env, null);
        terminated.terminate("enough");
        assertEquals(ErrorCode.WORKFLOW_TERMINATED, code(terminated::result));
        var cancelled = between(env, null);
        cancelled.cancel();
        assertEquals(ErrorCode.WORKFLOW_CANCELED, code(cancelled::result));
        var late = between(env, Duration.ofMinutes(1));
        assertEquals(ErrorCode.WORKFLOW_TIMEOUT, code(late::result));
    }

    @Test
    void cancelledWhileATaskWaitsToBeRetried() {
        var charge = env.mockTask(Elsewhere::charge).failsWith(new IOException("busy"));
        var run = env.startWorkflow(TestWorkflowEnvironmentTest::order, 1);
        run.cancel();
        assertEquals(ErrorCode.WORKFLOW_CANCELED, code(run::result));
        env.advanceTime(Duration.ofDays(1));
        assertEquals(1, charge.callCount());
    }

    @Test
    void aMockCanUseTheEnvironment() {
        var other = env.startWorkflow(TestWorkflowEnvironmentTest::waits);
        env.mockTask(Elsewhere::charge)
                .withFn(
                        cents -> {
                            other.sendEvent("go", "from the mock");
                            return "paid";
                        });
        assertEquals("paid", env.executeWorkflow(TestWorkflowEnvironmentTest::order, 1));
        assertEquals("from the mock", other.result());
    }

    @Workflow
    static String log(WorkflowContext ctx) {
        var said = new StringBuilder();
        ctx.registerUpdateHandler(Elsewhere::add, s -> said.append(s).length());
        for (int i = 0; i < 2; i++) {
            ctx.sleep(HOUR);
            said.append("|");
        }
        return said.toString();
    }

    @Test
    void updatesStayWhereTheyWereAnswered() {
        var run = env.startWorkflow(TestWorkflowEnvironmentTest::log);
        assertEquals(1, run.update(Elsewhere::add, "a"));
        env.advanceTime(HOUR);
        assertEquals(3, run.update(Elsewhere::add, "b"));
        env.advanceTime(HOUR);
        assertEquals("a|b|", run.result());
    }

    private static final AtomicInteger RUNS = new AtomicInteger();

    @Workflow
    static void unsteady(WorkflowContext ctx) {
        if (RUNS.incrementAndGet() % 2 == 1) {
            ctx.sleep(HOUR);
        }
        ctx.executeTask(Elsewhere::charge, 1).await();
    }

    @Test
    void codeThatIsNotDeterministic() {
        String message = failure(() -> env.executeWorkflow(TestWorkflowEnvironmentTest::unsteady));
        assertTrue(message.contains("is not deterministic"), message);
        assertTrue(message.contains("where it had called a timer"), message);
    }

    @Workflow
    static String countDown(WorkflowContext ctx, int n) {
        if (n != 0) {
            throw ctx.restartFresh(n - 1);
        }
        return "lift-off, run " + ctx.runId();
    }

    @Test
    void restarts() {
        assertEquals(
                "lift-off, run test-run-3",
                env.executeWorkflow(TestWorkflowEnvironmentTest::countDown, 2));
        String endless =
                failure(() -> env.executeWorkflow(TestWorkflowEnvironmentTest::countDown, -1));
        assertTrue(endless.contains("goes on; it may restart or wait for ever"), endless);
    }

    @Workflow
    static List<String> much(WorkflowContext ctx) {
        var seen = new ArrayList<String>();
        seen.add(ctx.execute("step", String.class, () -> "recorded"));
        try (var session = ctx.createSession()) {
            seen.add(session.executeTask(Elsewhere::charge, 1).await());
        }
        seen.add(ctx.waitForEventWithTimeout("never", HOUR) ? "came" : "never came");
        seen.add(ctx.patched("new") ? "new" : "old");
        var first = ctx.executeTask(Elsewhere::charge, 2);
        var second = ctx.async(() -> ctx.executeTask(Elsewhere::charge, 3).await());
        seen.add(second.await() + first.await());
        try {
            ctx.sleep(HOUR.multipliedBy(9));
        } catch (WorkflowCanceledException e) {
            seen.add("cancelled");
        }
        return seen;
    }

    @Test
    void theRest() {
        env.mockTask(Elsewhere::charge).withFn(cents -> "paid " + cents);
        var run = env.startWorkflow(TestWorkflowEnvironmentTest::much);
        env.advanceTime(HOUR.multipliedBy(2));
        run.cancel();
        assertEquals(
                List.of("recorded", "paid 1", "never came", "new", "paid 3paid 2", "cancelled"),
                run.result());
    }

    @Test
    void workflowsThatCannotStart() {
        var options = StartWorkflowOptions.taskQueue("q").workflowId("one");
        env.startWorkflow(TestWorkflowEnvironmentTest::waits, options);
        assertEquals(
                ErrorCode.WORKFLOW_ALREADY_EXISTS,
                code(() -> env.startWorkflow(TestWorkflowEnvironmentTest::waits, options)));
        assertThrows(
                OrcherException.class,
                () -> new TestWorkflowHandle<>(env, "one", null).query(Elsewhere::items));
    }

    @Test
    void anIdStartsOnceUnlessThePolicyAllowsMore() {
        var completed = StartWorkflowOptions.taskQueue("q").workflowId("completed");
        var failed = StartWorkflowOptions.taskQueue("q").workflowId("failed");
        assertEquals(
                4, env.startWorkflow(TestWorkflowEnvironmentTest::twice, 2, completed).result());
        var first = env.startWorkflow(TestWorkflowEnvironmentTest::waits, failed);
        first.terminate("enough");

        for (var policy : WorkflowIdReusePolicy.values()) {
            boolean never = policy == WorkflowIdReusePolicy.REJECT_DUPLICATE;
            assertEquals(
                    never || policy == WorkflowIdReusePolicy.ALLOW_DUPLICATE_FAILED_ONLY,
                    refuses(completed.workflowIdReusePolicy(policy)),
                    "completed, " + policy);
            assertEquals(never, refuses(failed.workflowIdReusePolicy(policy)), "failed, " + policy);
        }
        assertTrue(refuses(completed));
        assertTrue(refuses(failed));
    }

    /** Whether an id is refused to a workflow. One that starts is ended as it was before. */
    private boolean refuses(StartWorkflowOptions options) {
        try {
            if (options.workflowId().orElseThrow().equals("completed")) {
                env.startWorkflow(TestWorkflowEnvironmentTest::twice, 2, options).result();
            } else {
                env.startWorkflow(TestWorkflowEnvironmentTest::waits, options).terminate("enough");
            }
            return false;
        } catch (WorkflowException e) {
            assertEquals(ErrorCode.WORKFLOW_ALREADY_EXISTS, e.code());
            return true;
        }
    }

    @Test
    void anOpenRunMakesWayOnlyWhenAsked() {
        var options = StartWorkflowOptions.taskQueue("q").workflowId("one");
        env.startWorkflow(TestWorkflowEnvironmentTest::waits, options);
        String first = env.runs.get("one").runId();
        for (var policy : WorkflowIdReusePolicy.values()) {
            if (policy != WorkflowIdReusePolicy.TERMINATE_IF_RUNNING) {
                assertTrue(refuses(options.workflowIdReusePolicy(policy)), policy.toString());
            }
        }
        var next =
                env.startWorkflow(
                        TestWorkflowEnvironmentTest::waits,
                        options.workflowIdReusePolicy(WorkflowIdReusePolicy.TERMINATE_IF_RUNNING));
        assertNotEquals(first, env.runs.get("one").runId());
        assertEquals(WorkflowStatus.RUNNING, next.status());
    }

    @Workflow
    static String catches(WorkflowContext ctx) {
        try {
            ctx.executeChildWorkflow(TestWorkflowEnvironmentTest::twice, -1).await();
            return "";
        } catch (ChildWorkflowFailedException e) {
            return e.reason();
        }
    }

    @Test
    void aChildThatFails() {
        assertEquals("it is negative", env.executeWorkflow(TestWorkflowEnvironmentTest::catches));
    }
}
