package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.WorkflowCanceledException;
import io.orcher.internal.proto.kernel.Command;
import io.orcher.internal.proto.kernel.Commands;
import io.orcher.internal.proto.kernel.CompleteRun;
import io.orcher.internal.proto.kernel.End;
import io.orcher.internal.proto.kernel.EndCancelled;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.Outcome;
import io.orcher.internal.proto.kernel.ProtocolErrorKind;
import io.orcher.internal.proto.kernel.QueryAnswer;
import io.orcher.internal.proto.kernel.QueryAsked;
import io.orcher.internal.proto.kernel.RecordValue;
import io.orcher.internal.proto.kernel.Resolution;
import io.orcher.internal.proto.kernel.RunActivation;
import io.orcher.internal.proto.kernel.RunActivationResult;
import io.orcher.internal.proto.kernel.RunRef;
import io.orcher.internal.proto.kernel.RunStarted;
import io.orcher.internal.proto.kernel.UpdateAnswer;
import io.orcher.internal.proto.kernel.UpdateArrived;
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

    final WorkflowRunner runner;
    final RunRef ref;
    final RunStarted started;
    final Random random;
    final Map<String, ByteString> state = new HashMap<>();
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
        this.now = at;
        this.novel = !replaying;
    }

    // What the workflow's code does.

    /** A durable call the code made. */
    final class Call {
        final long sequence;
        final String id;

        /**
         * The call as sdk-core takes it: identified only (its kind and what it called for) when
         * history answers it, whole otherwise. Null for one that is not to be sent.
         */
        private final Function<Boolean, Command.Builder> what;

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

        private Call(long sequence, String id, Function<Boolean, Command.Builder> what) {
            this.sequence = sequence;
            this.id = id;
            this.what = what;
        }

        boolean isSealed() {
            return sealed;
        }

        /** Whether history holds its outcome, whether or not the code has been given it. */
        boolean isAnswered() {
            return settled.containsKey(id);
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
                if (outcome != null && !(isCancelling() && cancelSequence < outcome.sequence)) {
                    if (outcome.at.isAfter(now)) {
                        now = outcome.at;
                    }
                    return outcome.outcome;
                }
                if (isCancelling()) {
                    cancelDelivered = true;
                    if (recorded.contains(id)) {
                        reached = true;
                    } else if (!sent) {
                        withdrawn = true;
                    }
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

    boolean isCancelDelivered() {
        return cancelDelivered;
    }

    boolean isNovel() {
        return novel;
    }

    Instant now() {
        return now;
    }

    /**
     * Checks that the thread calling is the one whose turn it is. No other may touch the run.
     *
     * @throws Dropped when the run's code is to end
     */
    void checkUsable() {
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
        var call = new Call(sequence, runner.stepNames.name(kind, sequence, name), what);
        issued.add(call);
        open.add(call);
        Settled known = settled.get(call.id);
        if (known != null && known.sequence <= given) {
            call.outcome = known;
        } else if (kind != StepNames.Kind.VALUE) {
            waiting.computeIfAbsent(call.id, id -> new ArrayList<>()).add(call);
        }
        return call;
    }

    /**
     * Runs {@code step}, records what it returned and returns that, or returns what history
     * recorded and does not run it.
     */
    Outcome recordValue(String stepName, Callable<ByteString> step) {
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
        Settled known = settled.get(call.id);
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
        checkpoint();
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
                        .setCommands(Commands.newBuilder().addAllCommands(commands()))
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
                case STEP -> settle(resolution, sequence, resolution.getStep().getOutcome());
                case TIMER -> settle(resolution, sequence, null);
                default -> {}
            }
            queue.add(new Pending(sequence, resolution));
        }
    }

    private void settle(Resolution resolution, long sequence, Outcome outcome) {
        // The first is the one the run observes.
        settled.putIfAbsent(
                resolution.getStepId(),
                new Settled(sequence, Times.of(resolution.getAt()), outcome));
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
                current = coroutine;
                busySince = clock();
                coroutine.resume();
                awaitTurn(coroutine);
                busySince = 0;
                current = null;
                if (ended) {
                    return;
                }
            }
            coroutines.removeIf(Coroutine::isDone);
        }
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
    private void give(Pending pending) {
        Resolution resolution = pending.resolution;
        given = pending.sequence;
        if (!resolution.getReplaying()) {
            novel = true;
        }
        switch (resolution.getWhatCase()) {
            case STEP, TIMER -> {
                List<Call> calls = waiting.remove(resolution.getStepId());
                if (calls != null) {
                    Settled outcome = settled.get(resolution.getStepId());
                    calls.forEach(call -> call.outcome = outcome);
                }
            }
            case UPDATE -> {
                // One without a time is not in history: it waits for this activation's answer.
                if (!resolution.hasAt()) {
                    refuse(resolution.getUpdate());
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

    private void refuse(UpdateArrived update) {
        updates.add(
                UpdateAnswer.newBuilder()
                        .setUpdateId(update.getUpdateId())
                        .setRejected(noHandler("update", update.getName()))
                        .build());
    }

    void answerQueries(Collection<QueryAsked> asked) {
        for (QueryAsked query : asked) {
            queries.add(
                    QueryAnswer.newBuilder()
                            .setQueryId(query.getQueryId())
                            .setFailure(noHandler("query", query.getName()))
                            .build());
        }
    }

    private Failure.Builder noHandler(String what, String name) {
        return Failure.newBuilder()
                .setMessage(
                        "workflow \""
                                + ref.getWorkflowType()
                                + "\" has no handler for the "
                                + what
                                + " \""
                                + name
                                + "\"");
    }

    /**
     * Whether the run is replayed next. The engine records an update where it gets the answer,
     * which is not where the code has got to.
     */
    boolean hasAnsweredUpdates() {
        return !updates.isEmpty();
    }

    /** Every call made in this activation, as sdk-core takes them. */
    private List<Command> commands() {
        var commands = new ArrayList<Command>();
        for (Call call : issued) {
            if (call.withdrawn) {
                continue;
            }
            boolean satisfied = call.isAnswered() || call.reached;
            Command.Builder command = call.what.apply(satisfied);
            if (command != null) {
                commands.add(
                        command.setSeq(call.sequence)
                                .setStepId(call.id)
                                .setSatisfied(satisfied)
                                .build());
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
        var commands = Commands.newBuilder().addAllCommands(commands());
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
        if (cancelDelivered && Failures.find(failure, WorkflowCanceledException.class) != null) {
            commands.addCommands(
                    Command.newBuilder().setEndCancelled(EndCancelled.getDefaultInstance()));
            return answer.setCommands(commands).build();
        }
        LOG.log(
                System.Logger.Level.WARNING,
                "workflow \""
                        + ref.getWorkflowType()
                        + "\" failed, workflow id "
                        + ref.getWorkflowId()
                        + ", run id "
                        + ref.getRunId(),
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
                        "workflow \""
                                + ref.getWorkflowType()
                                + "\" still runs after the worker dropped it. It may catch"
                                + " Throwable or block in a finally block. Workflow id "
                                + ref.getWorkflowId());
            }
        }
        current = null;
        coroutines.clear();
    }
}
