package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.orcher.ChildWorkflowFailedException;
import io.orcher.OrphanPolicy;
import io.orcher.Query;
import io.orcher.RetryPolicy;
import io.orcher.TypeOf;
import io.orcher.Update;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import io.orcher.internal.proto.kernel.Command;
import io.orcher.internal.proto.kernel.End;
import io.orcher.internal.proto.kernel.RestartFresh;
import io.orcher.internal.proto.kernel.RunActivationResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What workflows do with events, children, queries, updates, patches and restarts. */
class StepsTest {
    @Workflow
    static List<Object> events(WorkflowContext ctx, String in) {
        var seen = new ArrayList<Object>();
        for (int i = 0; i < 2; i++) {
            seen.add(ctx.waitForEventWithTimeout("n", Integer.class, Duration.ofMinutes(1)));
            seen.add(ctx.time().now().getEpochSecond());
        }
        seen.add(ctx.waitForEvent("s", new TypeOf<List<String>>() {}).get(0));
        return seen;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void eventsAreTakenOldestFirst(boolean hold) {
        var history = new History(StepsTest::events, "null");
        history.event("s", "[\"early\"]");
        history.expect(hold, "await-0", "timer-1");
        history.event("n", "1");
        if (hold) {
            history.expect(true, "await-2", "timer-3");
        } else {
            history.expect(false, "await-0 (known)", "timer-1 (known)", "await-2", "timer-3");
        }
        history.fire("timer-1"); // the first wait's, which has no use for it
        history.fire("timer-3");
        history.event("n", "2");
        String done = "complete [1,3,null,5,\"early\"]";
        if (hold) {
            history.expect(true, "await-4 (known)", done);
        } else {
            history.expect(
                    false,
                    "await-0 (known)",
                    "timer-1 (known)",
                    "await-2 (known)",
                    "timer-3 (known)",
                    "await-4 (known)",
                    done);
        }
    }

    @Test
    void anEventThatIsThereNeedsNoTimer() {
        var history = new History(StepsTest::events, "null");
        history.event("n", "1");
        history.event("n", "2");
        history.event("s", "[\"x\"]");
        history.expect(
                false,
                "await-0 (known)",
                "await-2 (known)",
                "await-4 (known)",
                "complete [1,2,2,3,\"x\"]");
    }

    @Test
    void aCancellationComesBeforeALaterEvent() {
        var history = new History(StepsTest::events, "null");
        history.expect(false, "await-0", "timer-1");
        history.cancel();
        history.event("n", "1");
        history.expect(false, "await-0 (known)", "timer-1 (known)", "cancelled");
    }

    @Workflow
    static List<Boolean> plainEvents(WorkflowContext ctx, String in) {
        ctx.waitForEvent("go");
        return List.of(
                ctx.waitForEventWithTimeout("go", Duration.ofSeconds(1)),
                ctx.waitForEventWithTimeout("go", Duration.ofSeconds(1)));
    }

    @Test
    void anEventWithoutAValue() {
        var history = new History(StepsTest::plainEvents, "null");
        history.event("go", "null");
        history.event("go", "null");
        history.fire("timer-4");
        assertEquals("complete [true,false]", history.next(false).getLast());
    }

    interface Elsewhere {
        @Workflow(name = "child")
        String child(WorkflowContext ctx, int n);

        @Query(name = "t-own")
        int own(WorkflowContext ctx, int n);

        @Update(name = "t-add")
        int add(WorkflowContext ctx, int n);

        @Query(name = "t-size")
        int size(WorkflowContext ctx);
    }

    @Workflow
    static String parent(WorkflowContext ctx, String in) {
        var started =
                ctx.startChildWorkflow(Elsewhere::child, 1)
                        .workflowId("mine")
                        .taskQueue("other")
                        .orphanPolicy(OrphanPolicy.ABANDON)
                        .executionTimeout(Duration.ofHours(1))
                        .retryPolicy(RetryPolicy.maxAttempts(2))
                        .handle();
        assertEquals("", started.runId());
        var called = ctx.executeChildWorkflow(Elsewhere::child, 2);
        started.sendEvent("go", true);
        String first = called.await();
        started.cancel();
        try {
            return started.result();
        } catch (ChildWorkflowFailedException e) {
            String refused = "";
            try {
                ctx.startChildWorkflow(Elsewhere::child, 3).workflowId("");
            } catch (IllegalArgumentException empty) {
                refused = empty.getMessage();
            }
            return String.join(
                    "; ", first, started.runId(), "" + e.code(), e.getMessage(), refused);
        }
    }

    private static List<Command> calls(History history) {
        return history.runner
                .answer(history.activation(false).build())
                .getCommands()
                .getCommandsList();
    }

    @Test
    void childWorkflows() {
        var history = new History(StepsTest::parent, "null");
        List<Command> calls = calls(history);
        assertEquals(4, calls.size());
        var first = calls.get(0).getStartChild();
        assertEquals("mine", first.getWorkflowId());
        assertEquals("child", first.getWorkflowType());
        assertEquals("other", first.getTaskQueue());
        assertEquals("1", first.getInput(0).getData().toStringUtf8());
        assertEquals("ORPHAN_POLICY_ABANDON", first.getOrphanPolicy().name());
        assertEquals(3600, first.getExecutionTimeout().getSeconds());
        assertEquals(2, first.getRetryPolicy().getMaxAttempts());
        assertEquals("", calls.get(0).getStepId());
        var second = calls.get(1).getStartChild();
        assertEquals("lineage-child-1", second.getWorkflowId());
        assertEquals("q", second.getTaskQueue());
        assertEquals("ORPHAN_POLICY_CANCEL", second.getOrphanPolicy().name());
        assertFalse(second.hasRetryPolicy());
        assertEquals("value-2", calls.get(2).getStepId());
        var sent = calls.get(3).getSendEvent();
        assertEquals("mine go", sent.getWorkflowId() + " " + sent.getName());
        assertEquals("true", sent.getPayload().getData().toStringUtf8());

        history.record("mine", "lineage-child-1", "value-2");
        history.complete("value-2", "null");
        history.childEnds("lineage-child-1", End.END_COMPLETED, "\"done\"");
        calls = calls(history);
        assertEquals(5, calls.size());
        assertTrue(calls.get(1).getSatisfied());
        assertEquals("child", calls.get(1).getStartChild().getWorkflowType());
        assertTrue(calls.get(2).getSatisfied(), "the event is not sent again");
        assertEquals("value-3", calls.get(3).getStepId());
        assertEquals("mine", calls.get(4).getCancelChild().getStepId());

        history.record("value-3");
        history.complete("value-3", "null");
        history.childEnds("mine", End.END_CANCELLED, "");
        calls = calls(history);
        assertEquals(5, calls.size());
        assertEquals(
                "\"done; run-mine; CANCELLED; child workflow \\\"child\\\" (mine) failed: it was"
                        + " cancelled; child workflow \\\"child\\\": the workflow id is empty\"",
                calls.get(4).getCompleteRun().getResult().getData().toStringUtf8());
    }

    @Workflow
    static String checkpointed(WorkflowContext ctx, String in) {
        var child = ctx.startChildWorkflow(Elsewhere::child, 1).handle();
        child.sendEvent("go");
        ctx.execute("read", Integer.class, () -> 1);
        return child.result();
    }

    /**
     * A value recorded early, so that a crash does not run its step again, must not say that an
     * event was sent when it was not.
     */
    @Test
    void aCheckpointLeavesOutWhatTheEngineIsToDo() {
        var history = new History(StepsTest::checkpointed, "null");
        List<Command> answered = calls(history);
        assertEquals(1, history.checkpoints.size());
        List<Command> early = history.checkpoints.get(0).getCommands().getCommandsList();
        assertEquals(2, early.size());
        assertTrue(early.get(0).hasStartChild());
        assertEquals("value-2", early.get(1).getStepId());
        assertEquals(4, answered.size());
        assertEquals("value-1", answered.get(1).getStepId());
        assertTrue(answered.get(2).hasSendEvent());
        assertEquals(1, answered.get(2).getSeq());
    }

    @Workflow
    static String sendsThree(WorkflowContext ctx, String in) {
        var child = ctx.startChildWorkflow(Elsewhere::child, 1).handle();
        child.sendEvent("go", 1);
        child.sendEvent("go", 2);
        child.sendEvent("go", 3);
        return "sent";
    }

    /** sdk-core names a sent event by its number, and the engine sends one of each name. */
    @Test
    void everyEventSentHasItsOwnNumber() {
        assertEquals(
                List.of(1L, 2L, 3L),
                calls(new History(StepsTest::sendsThree, "null")).stream()
                        .filter(Command::hasSendEvent)
                        .map(Command::getSeq)
                        .toList());
    }

    @Query(name = "t-status")
    static String status(WorkflowContext ctx) {
        return ctx.getState("status", String.class).orElse("none");
    }

    @Query(name = "t-bad")
    static int bad(WorkflowContext ctx, String how) {
        switch (how) {
            case "waits" -> ctx.sleep(Duration.ofSeconds(1));
            case "changes" -> ctx.setState("status", "changed");
            case "errs" -> throw new AssertionError("oh no");
            default -> ctx.random().uuid();
        }
        return 0;
    }

    @Update(name = "t-rename")
    static String rename(WorkflowContext ctx, String name) {
        if (name.isEmpty()) {
            throw new IllegalArgumentException("a name is needed");
        }
        String before = status(ctx);
        ctx.setState("status", name);
        return before;
    }

    @Workflow
    static String asked(WorkflowContext ctx, String in) {
        var items = new ArrayList<Integer>();
        ctx.registerQueryHandler(Elsewhere::own, n -> n * 3);
        ctx.registerQueryHandler(Elsewhere::size, items::size);
        ctx.registerUpdateHandler(
                Elsewhere::add,
                n -> {
                    items.add(n);
                    return items.size();
                });
        ctx.setState("status", "waiting");
        ctx.sleep(Duration.ofSeconds(1));
        return status(ctx) + " " + items + " " + ctx.random().uuid();
    }

    @Test
    void queriesAndUpdates() {
        var history = new History(StepsTest::asked, "null");
        String handler =
                "a query or update handler only reads and changes the workflow's state, and can't"
                        + " run steps or wait";
        assertEquals(
                List.of(
                        "\"waiting\"",
                        "42",
                        "0",
                        "workflow \"asked\" has no handler for the query \"t-none\"",
                        handler,
                        "a query can't change the workflow's state; an update can",
                        "java.lang.AssertionError: oh no",
                        "0"),
                history.ask(
                        "t-status",
                        "t-own 14",
                        "t-size",
                        "t-none",
                        "t-bad \"waits\"",
                        "t-bad \"changes\"",
                        "t-bad \"errs\"",
                        "t-bad \"random\""));
        assertTrue(history.ask("t-own \"x\"").get(0).startsWith("the argument of query \"t-own\""));

        history.update("t-rename", "\"\"");
        assertEquals(List.of("failed a name is needed"), history.ask());
        assertEquals(0, history.runner.held(), "it does not go on from where it was");
        history.forgetLast();
        history.update("t-gone", "1");
        assertEquals(
                List.of("rejected workflow \"asked\" has no handler for the update \"t-gone\""),
                history.ask());
        history.forgetLast();

        history.update("t-add", "7");
        assertEquals(List.of("0", "did 1"), history.ask("t-size"));
        history.recordUpdate();
        // From here history holds it, and a replay applies it again.
        history.update("t-rename", "\"packed\"");
        assertEquals(
                List.of("1", "\"waiting\"", "did \"waiting\""), history.ask("t-size", "t-status"));
        history.recordUpdate();
        assertEquals(List.of("\"packed\""), history.ask("t-status"));
        history.fire("timer-0");
        String uuid = new Random(com.google.protobuf.ByteString.copyFrom(new byte[32])).uuid();
        assertEquals(
                "complete \"packed [7] " + uuid + "\"",
                history.next(true).getLast(),
                "the query took no random value");
    }

    @Workflow
    static List<Boolean> patched(WorkflowContext ctx, String in) {
        boolean first = ctx.patched("first");
        ctx.sleep(Duration.ofSeconds(1));
        boolean second = ctx.patched("second");
        ctx.sleep(Duration.ofSeconds(1));
        return List.of(first, second, ctx.patched("first"), ctx.patched("second"));
    }

    private static List<String> patches(History history, String... recorded) {
        var activation = history.activation(false).addAllRecordedPatches(List.of(recorded)).build();
        return history.runner.answer(activation).getCommands().getCommandsList().stream()
                .filter(Command::hasPatch)
                .map(
                        call ->
                                call.getPatch().getPatchId()
                                        + " "
                                        + call.getPatch().getTaken()
                                        + " at "
                                        + call.getSeq())
                .toList();
    }

    @Test
    void aPatchIsNotTakenWhereHistoryWentPastIt() {
        var history = new History(StepsTest::patched, "null");
        assertEquals(List.of("first true at 0"), patches(history), "a new run");
        history.record("timer-0");
        history.fire("timer-0");
        assertEquals(List.of("first false at 0", "second true at 1"), patches(history));
        assertEquals(List.of("first true at 0", "second true at 1"), patches(history, "first"));
    }

    @Workflow
    static int restarts(WorkflowContext ctx, int n) {
        throw switch (n) {
            case 0 -> ctx.restartFresh(1);
            case 1 ->
                    new IllegalStateException(
                            ctx.restartFresh(2)
                                    .workflowType("v2")
                                    .taskQueue("new")
                                    .timeout(Duration.ofHours(1))
                                    .retryPolicy(RetryPolicy.maxAttempts(4)));
            case 2 -> ctx.restartFresh(1).timeout(Duration.ZERO);
            default -> ctx.restartFresh(unwritable());
        };
    }

    private static List<Object> unwritable() {
        var endless = new ArrayList<Object>();
        endless.add(endless);
        return endless;
    }

    private static RunActivationResult restart(int n) {
        var history = new History(StepsTest::restarts, "" + n);
        return history.runner.answer(history.activation(false).build());
    }

    @Test
    void restartsWithAFreshHistory() {
        RestartFresh plain = restart(0).getCommands().getCommands(0).getRestartFresh();
        assertEquals("1", plain.getInput(0).getData().toStringUtf8());
        assertEquals("", plain.getWorkflowType() + plain.getTaskQueue());
        assertFalse(plain.hasRetryPolicy());
        RestartFresh asAsked = restart(1).getCommands().getCommands(0).getRestartFresh();
        assertEquals("v2 new", asAsked.getWorkflowType() + " " + asAsked.getTaskQueue());
        assertEquals(3600, asAsked.getExecutionTimeout().getSeconds());
        assertEquals(4, asAsked.getRetryPolicy().getMaxAttempts());
        assertTrue(restart(2).getWorkflowFailed().getMessage().contains("above zero"));
        assertTrue(
                restart(3).getWorkflowFailed().getMessage().contains("can't be written as JSON"));
    }
}
