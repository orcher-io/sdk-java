package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.OrcherException;
import io.orcher.RestartFresh;
import io.orcher.WorkflowCanceledException;
import io.orcher.internal.Registry.HandlerDefinition;
import io.orcher.internal.proto.kernel.AwaitEvent;
import io.orcher.internal.proto.kernel.Command;
import io.orcher.internal.proto.kernel.Commands;
import io.orcher.internal.proto.kernel.CompleteRun;
import io.orcher.internal.proto.kernel.End;
import io.orcher.internal.proto.kernel.EndCancelled;
import io.orcher.internal.proto.kernel.EventArrived;
import io.orcher.internal.proto.kernel.Outcome;
import io.orcher.internal.proto.kernel.Patch;
import io.orcher.internal.proto.kernel.Payload;
import io.orcher.internal.proto.kernel.ProtocolErrorKind;
import io.orcher.internal.proto.kernel.QueryAnswer;
import io.orcher.internal.proto.kernel.QueryAsked;
import io.orcher.internal.proto.kernel.RecordValue;
import io.orcher.internal.proto.kernel.Resolution;
import io.orcher.internal.proto.kernel.RunActivation;
import io.orcher.internal.proto.kernel.RunActivationResult;
import io.orcher.internal.proto.kernel.RunRef;
import io.orcher.internal.proto.kernel.RunStarted;
import io.orcher.internal.proto.kernel.StartTimer;
import io.orcher.internal.proto.kernel.UpdateAnswer;
import io.orcher.internal.proto.kernel.UpdateArrived;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * A workflow run whose code this worker is running.
 *
 * <p>The code runs as coroutines, one at a time: the workflow's method, and one for each branch.
 * Each runs until it waits for something. Once all of them wait, the run is given the next outcome
 * its history holds and they run again. Outcomes are given one by one, in the order they were
 * recorded, whether they came in one activation or in several. So the code takes its steps in the
 * same order when it is replayed as when it first ran.
 */
final class Run {
    private static final System.Logger LOG = System.getLogger("io.orcher.Workflow");

    /** How long a dropped run's code has to end. */
    private static final long DROP_NANOS = TimeUnit.SECONDS.toNanos(10);

    /** What a step settled to. The outcome is null for a timer. */
    record Settled(long sequence, Instant at, Outcome outcome) {}

    private record Pending(long sequence, Resolution resolution) {}

    /** An event the code has not taken. */
    record Event(long sequence, Instant at, ByteString value) {}

    /** Answers a query or an update. */
    @FunctionalInterface
    interface Handler {
        ByteString answer(List<Payload> args) throws Exception;
    }

    /** What an update that was not applied failed with. */
    static final class Rejected extends Exception {
        private static final long serialVersionUID = 1L;

        Rejected(String message) {
            super(message);
        }
    }

    final WorkflowRunner runner;
    final RunRef ref;
    final RunStarted started;
    final Random random;
    final Map<String, ByteString> state = new HashMap<>();
    final Instant startedAt;
    private Instant now;
    private boolean verify;

    /** The activation being answered, by its id. */
    private ByteString activation;

    private final List<Coroutine> coroutines = new ArrayList<>();
    private volatile Coroutine current;

    /** Ends the code: nothing it does from here on is kept. */
    private volatile boolean dropped;

    /** What the run's steps settled to, by id, including what the code has not been given yet. */
    private final Map<String, Settled> settled = new HashMap<>();

    /** The resolutions the code has not been given yet. */
    private final Queue<Pending> queue = new ArrayDeque<>();

    /** The sequence of the last resolution the code was given, and of the last one that came. */
    private long given;

    private long loaded;

    /** Every step the history records. */
    private Set<String> recorded = Set.of();

    /** Every step the code has called so far. */
    private final Set<String> named = new HashSet<>();

    /** Whether each patch was taken, as the history records and as the code was told. */
    private Map<String, Boolean> recordedPatches = Map.of();

    private final Map<String, Boolean> patches = new HashMap<>();

    /** The events the code has not taken, by name, the oldest first. */
    private final Map<String, Queue<Event>> events = new HashMap<>();

    /** The run ids of children, by workflow id. */
    private final Map<String, String> children = new HashMap<>();

    /** The handlers the code registered, by name. */
    final Map<String, Handler> queryHandlers = new HashMap<>();

    final Map<String, Handler> updateHandlers = new HashMap<>();

    /** The updates that wait for this activation's answer. */
    private final List<UpdateArrived> asked = new ArrayList<>();

    private final List<UpdateAnswer> updates = new ArrayList<>();
    private final List<QueryAnswer> queries = new ArrayList<>();

    /** Whether the code is past what an earlier activation ran. */
    private boolean novel;

    private long nextSequence;

    /** Every call without an outcome yet, by step id. */
    private final Map<String, List<Call>> waiting = new HashMap<>();

    /** Every call made in this activation, in order. */
    private final List<Call> issued = new ArrayList<>();

    /** Every call whose options can still change. */
    private final List<Call> open = new ArrayList<>();

    /** Whether the code is in a step that {@link #recordValue} runs. */
    private boolean inStep;

    /** "query" or "update" while the handler of one runs, and otherwise null. */
    private String handling;

    private boolean cancelAsked;
    private long cancelSequence;
    private boolean cancelDelivered;

    private boolean ended;
    private ByteString result;
    private Throwable failure;

    /** When the code was last let run, or 0 while it waits or runs a step. */
    private volatile long busySince;

    Run(
            WorkflowRunner runner,
            RunRef ref,
            RunStarted started,
            Random random,
            Instant at,
            boolean replaying) {
        this.runner = runner;
        this.ref = ref;
        this.started = started;
        this.random = random;
        this.startedAt = at;
        this.now = at;
        this.novel = !replaying;
    }

    // What the workflow's code does.

    /** A durable call the code made. */
    final class Call {
        final long sequence;
        private final StepNames.Kind kind;
        private String id;

        /**
         * The call as sdk-core takes it: identified only (its kind and what it called for) when
         * history answers it, whole otherwise. Null for one that is not to be sent.
         */
        private final Function<Boolean, Command.Builder> what;

        /** Has the engine do something more, once: when a value is recorded. Null for nothing. */
        private Command also;

        /** It is sent even if the workflow is cancelled before it is. */
        private boolean kept;

        /** Set once the code can have it. */
        private Settled outcome;

        /** The engine has been told of the call, or soon will be. */
        private boolean sent;

        /**
         * History records the call, and the workflow stopped waiting for it when it was cancelled:
         * it is named, and not sent again.
         */
        private boolean reached;

        /**
         * The call was never sent, since what it was for is settled: the workflow learned it was
         * cancelled where it would have waited for it.
         */
        private boolean withdrawn;

        /** Its options no longer change. */
        private boolean sealed;

        private Call(StepNames.Kind kind, long sequence, Function<Boolean, Command.Builder> what) {
            this.kind = kind;
            this.sequence = sequence;
            this.what = what;
        }

        String id() {
            return id;
        }

        /** Gives it the id its step is known by, and what came of that step. */
        void name(String id) {
            if (this.id != null) {
                named.remove(this.id);
                List<Call> others = waiting.get(key());
                if (others != null) {
                    others.remove(this);
                }
            }
            this.id = id;
            named.add(id);
            outcome = null;
            Settled known = settled.get(key());
            if (known != null && known.sequence <= given) {
                outcome = known;
            } else if (kind != StepNames.Kind.VALUE && kind != StepNames.Kind.AWAIT) {
                waiting.computeIfAbsent(key(), key -> new ArrayList<>()).add(this);
            }
        }

        private String key() {
            return kind == StepNames.Kind.CHILD ? childKey(id) : id;
        }

        void keep() {
            kept = true;
        }

        void seal() {
            sealed = true;
        }

        /** Stops waiting for it. */
        private void abandon() {
            if (recorded.contains(id)) {
                reached = true;
            } else if (!sent && !kept) {
                withdrawn = true;
            }
        }

        boolean isSealed() {
            return sealed;
        }

        /** Whether history holds its outcome, whether or not the code has been given it. */
        boolean isAnswered() {
            return settled.containsKey(key());
        }

        /**
         * Waits for its outcome.
         *
         * @throws WorkflowCanceledException when this is the wait at which the workflow learns that
         *     it was asked to cancel: the first one that did not have its outcome before the
         *     request came
         */
        Outcome await() {
            checkUsable();
            while (true) {
                if (withdrawn) {
                    throw new WorkflowCanceledException();
                }
                if (outcome != null && !isCancelledBy(outcome.sequence)) {
                    observe(outcome.at);
                    return outcome.outcome;
                }
                if (isCancelling()) {
                    cancelDelivered = true;
                    abandon();
                    throw new WorkflowCanceledException();
                }
                park(() -> outcome != null || isCancelling());
            }
        }
    }

    /** Whether the run was asked to cancel and its code has not been told. */
    private boolean isCancelling() {
        return cancelAsked && !cancelDelivered;
    }

    /** Whether the code is to be told of a cancellation before what history holds there. */
    private boolean isCancelledBy(long sequence) {
        return isCancelling() && cancelSequence < sequence;
    }

    /** Moves the workflow's clock to when what its code learned happened. */
    private void observe(Instant at) {
        if (at.isAfter(now)) {
            now = at;
        }
    }

    /** A child's key: its workflow id, which the code may choose, kept apart from steps' ids. */
    private static String childKey(String workflowId) {
        return "child:" + workflowId;
    }

    /** A child's run id, or empty until the code has learned it. */
    String childRun(String workflowId) {
        return children.getOrDefault(workflowId, "");
    }

    boolean isCancelDelivered() {
        return cancelDelivered;
    }

    /** A run that is dropped does nothing new: its code ends here to be run again later. */
    boolean isNovel() {
        return novel && !dropped;
    }

    Instant now() {
        return now;
    }

    /** Checks that the code calling can run steps and wait. */
    void checkUsable() {
        checkTurn();
        if (handling != null) {
            throw new IllegalStateException(
                    "a query or update handler only reads and changes the workflow's state, and"
                            + " can't run steps or wait");
        }
    }

    boolean isInQuery() {
        return "query".equals(handling);
    }

    /**
     * Checks that the thread calling is the one whose turn it is. No other may touch the run.
     *
     * @throws Dropped when the run's code is to end
     */
    void checkTurn() {
        Coroutine mine = current;
        if (mine == null || !mine.isCurrentThread()) {
            throw new IllegalStateException(
                    "a workflow's context was used from a thread the workflow did not start with"
                            + " ctx.async, or after the workflow ended");
        }
        if (dropped) {
            throw new Dropped();
        }
        if (inStep) {
            throw new IllegalStateException(
                    "a step run with ctx.execute can't use the workflow's context: a replay does"
                            + " not run it");
        }
    }

    /** Adds a coroutine. It first runs when its turn comes. */
    void start(String name, Runnable body) {
        coroutines.add(
                new Coroutine(
                        "orcher-" + ref.getWorkflowType() + "-" + ref.getWorkflowId() + name,
                        body));
    }

    /** Runs the workflow's own method, whose end is the run's. */
    void startWorkflow(Callable<ByteString> method) {
        start(
                "",
                () -> {
                    ByteString value = null;
                    Throwable thrown = null;
                    try {
                        value = method.call();
                    } catch (Throwable e) {
                        thrown = e;
                    }
                    if (!dropped) {
                        ended = true;
                        result = value;
                        failure = thrown;
                    }
                });
    }

    /** Gives up the turn until {@code ready}. */
    void park(BooleanSupplier ready) {
        seal();
        current.park(ready);
        if (dropped) {
            throw new Dropped();
        }
    }

    /** Fixes the options of every call made so far. */
    private void seal() {
        open.forEach(call -> call.sealed = true);
        open.clear();
    }

    /**
     * Makes a durable call. It takes its number whether or not history answers it, so the calls
     * after it are named the same on every replay.
     */
    Call issue(StepNames.Kind kind, String name, Function<Boolean, Command.Builder> what) {
        long sequence = nextSequence++;
        var call = new Call(kind, sequence, what);
        issued.add(call);
        open.add(call);
        call.name(
                kind == StepNames.Kind.CHILD
                        ? runner.stepNames.child(ref, started, sequence)
                        : runner.stepNames.name(kind, sequence, name));
        return call;
    }

    Call startTimer(String name, Duration duration) {
        return issue(
                StepNames.Kind.TIMER,
                name,
                satisfied ->
                        Command.newBuilder()
                                .setStartTimer(
                                        StartTimer.newBuilder().setDuration(Times.of(duration))));
    }

    /**
     * Takes the oldest event of that name.
     *
     * @param timeout how long to wait for one, or null for no limit
     * @return null when the timeout passed first
     */
    Event waitForEvent(String name, Duration timeout) {
        var await = AwaitEvent.newBuilder().setName(name);
        if (timeout != null) {
            await.setTimeout(Times.of(timeout));
        }
        Call wait =
                issue(
                        StepNames.Kind.AWAIT,
                        name,
                        satisfied -> Command.newBuilder().setAwaitEvent(await));
        // A deadline is a timer of its own, which takes its number whether or not the event is here
        // already.
        Call deadline = timeout == null ? null : startTimer("event_timeout_" + name, timeout);
        while (true) {
            Settled passed = deadline == null ? null : deadline.outcome;
            Queue<Event> arrived = events.get(name);
            Event oldest = arrived == null ? null : arrived.peek();
            if (oldest != null
                    && !isCancelledBy(oldest.sequence)
                    && (passed == null || oldest.sequence < passed.sequence)) {
                arrived.remove();
                observe(oldest.at);
                wait.reached = true;
                if (deadline != null && passed == null) {
                    deadline.abandon();
                }
                return oldest;
            }
            if (passed != null && !isCancelledBy(passed.sequence)) {
                observe(passed.at);
                wait.reached = true;
                return null;
            }
            if (isCancelling()) {
                cancelDelivered = true;
                wait.abandon();
                if (deadline != null) {
                    deadline.abandon();
                }
                throw new WorkflowCanceledException();
            }
            park(
                    () -> {
                        Queue<Event> now = events.get(name);
                        return now != null && !now.isEmpty()
                                || deadline != null && deadline.outcome != null
                                || isCancelling();
                    });
        }
    }

    /**
     * Whether the run takes the new side of a change to its code. It does unless its history went
     * past this point without the change.
     */
    boolean isPatched(String id) {
        Boolean known = patches.get(id);
        if (known != null) {
            return known;
        }
        boolean taken = recordedPatches.containsKey(id) || named.containsAll(recorded);
        patches.put(id, taken);
        // It takes no number, so adding or removing one renames no step.
        var call =
                new Call(
                        null,
                        nextSequence,
                        satisfied ->
                                Command.newBuilder()
                                        .setPatch(
                                                Patch.newBuilder().setPatchId(id).setTaken(taken)));
        call.id = "";
        call.keep();
        issued.add(call);
        return taken;
    }

    /**
     * Runs {@code step}, records what it returned and returns that, or returns what history
     * recorded and does not run it.
     *
     * @param also what the engine is to do when it records the value, and so once; or null
     */
    Outcome recordValue(String stepName, Command also, Callable<ByteString> step) {
        var taken = new Outcome[1];
        Call call =
                issue(
                        StepNames.Kind.VALUE,
                        stepName,
                        satisfied -> {
                            if (taken[0] == null) {
                                return null; // it is running or did not run
                            }
                            var value = RecordValue.newBuilder();
                            if (!satisfied) {
                                value.setOutcome(taken[0]);
                            }
                            return Command.newBuilder().setRecordValue(value);
                        });
        Settled known = settled.get(call.key());
        if (known != null) {
            taken[0] = known.outcome;
            return known.outcome;
        }
        if (verify) {
            // A release check runs nothing its history does not hold.
            park(() -> false);
        }
        var outcome = Outcome.newBuilder().setAttempts(1);
        busySince = 0;
        inStep = true;
        try {
            outcome.setEnd(End.END_COMPLETED).setValue(Codec.payload(step.call()));
        } catch (Exception e) {
            outcome.setEnd(End.END_FAILED).setFailure(Failures.of(e));
        } finally {
            inStep = false;
            busySince = clock();
        }
        taken[0] = outcome.build();
        call.also = also;
        if (also == null) {
            checkpoint();
        }
        return taken[0];
    }

    /**
     * Tells the engine what the run has done so far, so that a crash later in the activation does
     * not run a step again.
     */
    private void checkpoint() {
        if (runner.checkpoint == null || verify || dropped) {
            return;
        }
        seal();
        issued.forEach(call -> call.sent = true);
        runner.checkpoint.accept(
                RunActivationResult.newBuilder()
                        .setActivationId(activation)
                        .setCommands(Commands.newBuilder().addAllCommands(commands(true)))
                        .build());
    }

    // What the runner does.

    boolean isEnded() {
        return ended;
    }

    boolean isDropped() {
        return dropped;
    }

    long loaded() {
        return loaded;
    }

    void goOn() {
        novel = true;
    }

    /** Takes in what an activation adds to what the run holds. */
    void load(RunActivation from) throws Refusal {
        activation = from.getActivationId();
        verify =
                from.getMode()
                        == io.orcher.internal.proto.kernel.ActivationMode.ACTIVATION_MODE_VERIFY;
        recorded = new HashSet<>(from.getRecordedStepsList());
        recordedPatches = new HashMap<>();
        from.getRecordedPatchesList().forEach(id -> recordedPatches.put(id, true));
        for (Resolution resolution : from.getResolutionsList()) {
            // One without a number keeps its place in the list.
            long sequence = resolution.getSequence() == 0 ? loaded + 1 : resolution.getSequence();
            loaded = Math.max(loaded, sequence);
            switch (resolution.getWhatCase()) {
                case WHAT_NOT_SET ->
                        throw new Refusal(
                                ProtocolErrorKind.PROTOCOL_ERROR_KIND_UNKNOWN_RESOLUTION,
                                "the activation holds an outcome this SDK does not know");
                case STARTED -> {
                    continue;
                }
                case STEP ->
                        settle(
                                resolution.getStepId(),
                                resolution,
                                sequence,
                                resolution.getStep().getOutcome());
                case TIMER -> settle(resolution.getStepId(), resolution, sequence, null);
                case CHILD ->
                        settle(
                                childKey(resolution.getChild().getChildWorkflowId()),
                                resolution,
                                sequence,
                                resolution.getChild().getOutcome());
                default -> {}
            }
            queue.add(new Pending(sequence, resolution));
        }
    }

    private void settle(String key, Resolution resolution, long sequence, Outcome outcome) {
        // The first is the one the run observes.
        settled.putIfAbsent(key, new Settled(sequence, Times.of(resolution.getAt()), outcome));
    }

    /** Runs the code until it ends or has nothing left to go on. */
    void advance() throws Refusal {
        while (true) {
            takeTurns();
            Pending next = ended ? null : queue.poll();
            if (next == null) {
                return;
            }
            give(next);
        }
    }

    /** Runs each coroutine that can go on, in the order they were started, until none can. */
    private void takeTurns() throws Refusal {
        for (boolean progress = true; progress; ) {
            progress = false;
            // A coroutine may start others while it runs.
            for (int i = 0; i < coroutines.size(); i++) {
                Coroutine coroutine = coroutines.get(i);
                if (!coroutine.isReady()) {
                    continue;
                }
                progress = true;
                takeTurn(coroutine);
                if (ended) {
                    return;
                }
            }
            coroutines.removeIf(Coroutine::isDone);
        }
    }

    private void takeTurn(Coroutine coroutine) throws Refusal {
        current = coroutine;
        busySince = clock();
        coroutine.resume();
        awaitTurn(coroutine);
        busySince = 0;
        current = null;
    }

    /** Waits for the code to give up its turn, or to have had it too long. */
    private void awaitTurn(Coroutine coroutine) throws Refusal {
        long limit = runner.stuckAfter.toNanos();
        long left = limit;
        while (!coroutine.awaitBack(left)) {
            long since = busySince;
            left = since == 0 ? limit : limit - (System.nanoTime() - since);
            if (left <= 0) {
                // The code still runs, and is dropped where it next waits.
                dropped = true;
                coroutine.interrupt();
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    coroutine.awaitBack();
                                    drop();
                                });
                throw new Refusal(
                        "workflow \""
                                + ref.getWorkflowType()
                                + "\" ran for "
                                + runner.stuckAfter.toSeconds()
                                + " seconds without waiting for anything ORCHER knows about. It"
                                + " may be blocked on a lock, a queue or a call that belongs in a"
                                + " task, in ctx.execute or in ctx.async");
            }
        }
    }

    private static long clock() {
        // 0 is for no time at all.
        return System.nanoTime() | 1;
    }

    /** Lets the code have what a resolution says. */
    private void give(Pending pending) throws Refusal {
        Resolution resolution = pending.resolution;
        given = pending.sequence;
        if (!resolution.getReplaying()) {
            novel = true;
        }
        switch (resolution.getWhatCase()) {
            case STEP, TIMER -> answerCalls(resolution.getStepId());
            case CHILD -> {
                var child = resolution.getChild();
                if (!child.getChildRunId().isEmpty()) {
                    children.put(child.getChildWorkflowId(), child.getChildRunId());
                }
                answerCalls(childKey(child.getChildWorkflowId()));
            }
            case CHILD_STARTED -> {
                var child = resolution.getChildStarted();
                children.put(child.getChildWorkflowId(), child.getChildRunId());
            }
            case EVENT -> {
                EventArrived event = resolution.getEvent();
                events.computeIfAbsent(event.getName(), name -> new ArrayDeque<>())
                        .add(
                                new Event(
                                        pending.sequence,
                                        Times.of(resolution.getAt()),
                                        event.getPayload().getData()));
            }
            case UPDATE -> {
                if (resolution.hasAt()) {
                    // It was answered before, and runs again for what it changed.
                    try {
                        apply(resolution.getUpdate());
                    } catch (Refusal e) {
                        throw e;
                    } catch (Exception e) {
                        // As it failed then.
                    }
                } else {
                    // History does not hold it: it waits for this activation's answer.
                    asked.add(resolution.getUpdate());
                }
            }
            case CANCEL -> {
                // Only the first request is delivered.
                if (!cancelAsked) {
                    cancelAsked = true;
                    cancelSequence = pending.sequence;
                }
            }
            default -> {}
        }
    }

    private void answerCalls(String key) {
        List<Call> calls = waiting.remove(key);
        if (calls != null) {
            Settled outcome = settled.get(key);
            calls.forEach(call -> call.outcome = outcome);
        }
    }

    private ByteString apply(UpdateArrived update) throws Exception {
        return handle(
                "update",
                update.getName(),
                updateHandlers.get(update.getName()),
                runner.updates.get(update.getName()),
                update.getArgsList());
    }

    /**
     * Runs the handler of what was asked of the run: the one its code registered, or else the one
     * the program defines.
     *
     * @throws Refusal when it blocks
     */
    private ByteString handle(
            String what,
            String name,
            Handler registered,
            HandlerDefinition defined,
            List<Payload> args)
            throws Exception {
        Handler handler = registered;
        if (handler == null && defined != null && defined.runsHere()) {
            handler = given -> defined.answer(runner.codec, given, new RunContext(this));
        }
        if (handler == null) {
            throw new Rejected(
                    "workflow \""
                            + ref.getWorkflowType()
                            + "\" has no handler for the "
                            + what
                            + " \""
                            + name
                            + "\"");
        }
        Handler chosen = handler;
        var value = new ByteString[1];
        var thrown = new Throwable[1];
        var coroutine =
                new Coroutine(
                        "orcher-" + what + "-" + name,
                        () -> {
                            try {
                                value[0] = chosen.answer(args);
                            } catch (Throwable e) {
                                thrown[0] = e;
                            }
                        });
        handling = what;
        try {
            takeTurn(coroutine);
        } finally {
            handling = null;
        }
        if (thrown[0] instanceof Exception e) {
            throw e;
        }
        if (thrown[0] != null) {
            LOG.log(
                    System.Logger.Level.ERROR,
                    LogLine.of("the handler of the " + what + " \"" + name + "\" failed"),
                    thrown[0]);
            throw new OrcherException(thrown[0].toString(), thrown[0]);
        }
        return value[0];
    }

    /**
     * Answers what was asked in this activation, once the code has gone as far as it can. What was
     * asked of a run that failed goes unanswered, as in the other SDKs.
     */
    void answerAsked(Collection<QueryAsked> queried) throws Refusal {
        var updated = List.copyOf(asked);
        asked.clear();
        if (failure != null
                && Failures.find(failure, RestartFresh.class) == null
                && Failures.find(failure, WorkflowCanceledException.class) == null) {
            return;
        }
        for (QueryAsked query : queried) {
            var answer = QueryAnswer.newBuilder().setQueryId(query.getQueryId());
            String name = query.getName();
            try {
                answer.setValue(
                        Codec.payload(
                                handle(
                                        "query",
                                        name,
                                        queryHandlers.get(name),
                                        runner.queries.get(name),
                                        query.getArgsList())));
            } catch (Refusal e) {
                throw e;
            } catch (Exception e) {
                answer.setFailure(Failures.of(e));
            }
            queries.add(answer.build());
        }
        for (UpdateArrived update : updated) {
            var answer = UpdateAnswer.newBuilder().setUpdateId(update.getUpdateId());
            try {
                answer.setValue(Codec.payload(apply(update)));
            } catch (Refusal e) {
                throw e;
            } catch (Rejected e) {
                answer.setRejected(Failures.of(e));
            } catch (Exception e) {
                answer.setFailed(Failures.of(e));
            }
            updates.add(answer.build());
        }
    }

    /**
     * Whether the run is replayed next. The engine records an update where it gets the answer,
     * which is not where the code has got to.
     */
    boolean hasAnsweredUpdates() {
        return !updates.isEmpty();
    }

    /**
     * Every call made in this activation, as sdk-core takes them.
     *
     * @param early for a checkpoint, which records values and does nothing else. A value recorded
     *     with something for the engine to do is left out, or a crash after it would leave that
     *     undone
     */
    private List<Command> commands(boolean early) {
        var commands = new ArrayList<Command>();
        for (Call call : issued) {
            if (call.withdrawn || early && call.also != null) {
                continue;
            }
            boolean satisfied = call.isAnswered() || call.reached;
            Command.Builder command = call.what.apply(satisfied);
            if (command == null) {
                continue;
            }
            if (call.kind != StepNames.Kind.CHILD) {
                command.setStepId(call.id);
            }
            commands.add(command.setSeq(call.sequence).setSatisfied(satisfied).build());
            if (call.also != null) {
                // The engine knows an event by the number of the call that sent it.
                commands.add(call.also.toBuilder().setSeq(call.sequence).build());
            }
        }
        return commands;
    }

    /** What the activation did. */
    RunActivationResult answer() {
        var answer =
                RunActivationResult.newBuilder()
                        .setActivationId(activation)
                        .addAllQueries(queries)
                        .addAllUpdates(updates);
        queries.clear();
        updates.clear();
        var commands = Commands.newBuilder().addAllCommands(commands(false));
        issued.clear();
        if (failure == null) {
            if (ended) {
                commands.addCommands(
                        Command.newBuilder()
                                .setCompleteRun(
                                        CompleteRun.newBuilder().setResult(Codec.payload(result))));
            }
            return answer.setCommands(commands).build();
        }
        RestartFresh restart = Failures.find(failure, RestartFresh.class);
        if (restart != null) {
            commands.addCommands(
                    Command.newBuilder().setRestartFresh(((Restart) restart).command()));
            return answer.setCommands(commands).build();
        }
        if (cancelDelivered && Failures.find(failure, WorkflowCanceledException.class) != null) {
            commands.addCommands(
                    Command.newBuilder().setEndCancelled(EndCancelled.getDefaultInstance()));
            return answer.setCommands(commands).build();
        }
        LOG.log(
                System.Logger.Level.WARNING,
                LogLine.of(
                        "workflow \""
                                + ref.getWorkflowType()
                                + "\" failed, workflow id "
                                + ref.getWorkflowId()
                                + ", run id "
                                + ref.getRunId()),
                failure);
        // The engine names a workflow's failure by its message alone, as the other SDKs report it.
        return answer.setWorkflowFailed(Failures.of(failure).clearErrorType())
                .setCallsBeforeFailure(commands)
                .build();
    }

    /** Ends the run's code where it waits. What its finally blocks do is not kept. */
    void drop() {
        dropped = true;
        for (Coroutine coroutine : coroutines) {
            if (!coroutine.isWaiting()) {
                continue;
            }
            current = coroutine;
            coroutine.resume();
            if (!coroutine.awaitBack(DROP_NANOS)) {
                LOG.log(
                        System.Logger.Level.ERROR,
                        LogLine.of(
                                "workflow \""
                                        + ref.getWorkflowType()
                                        + "\" still runs after the worker dropped it. It may catch"
                                        + " Throwable or block in a finally block. Workflow id "
                                        + ref.getWorkflowId()));
            }
        }
        current = null;
        coroutines.clear();
    }
}
