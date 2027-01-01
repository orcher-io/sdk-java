package io.orcher.testing;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import io.orcher.ErrorCode;
import io.orcher.WorkflowException;
import io.orcher.WorkflowStatus;
import io.orcher.internal.Codec;
import io.orcher.internal.Registry.WorkflowDefinition;
import io.orcher.internal.Times;
import io.orcher.internal.proto.kernel.CancelAsked;
import io.orcher.internal.proto.kernel.ChildSettled;
import io.orcher.internal.proto.kernel.ChildStarted;
import io.orcher.internal.proto.kernel.Command;
import io.orcher.internal.proto.kernel.End;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.FailureCode;
import io.orcher.internal.proto.kernel.OrphanPolicy;
import io.orcher.internal.proto.kernel.Outcome;
import io.orcher.internal.proto.kernel.Payload;
import io.orcher.internal.proto.kernel.QueryAnswer;
import io.orcher.internal.proto.kernel.QueryAsked;
import io.orcher.internal.proto.kernel.Resolution;
import io.orcher.internal.proto.kernel.RestartFresh;
import io.orcher.internal.proto.kernel.RetryPolicy;
import io.orcher.internal.proto.kernel.RunActivation;
import io.orcher.internal.proto.kernel.RunActivationResult;
import io.orcher.internal.proto.kernel.RunRef;
import io.orcher.internal.proto.kernel.RunStarted;
import io.orcher.internal.proto.kernel.RunTask;
import io.orcher.internal.proto.kernel.StartChild;
import io.orcher.internal.proto.kernel.StepIdScheme;
import io.orcher.internal.proto.kernel.StepSettled;
import io.orcher.internal.proto.kernel.TimerElapsed;
import io.orcher.internal.proto.kernel.UpdateAnswer;
import io.orcher.internal.proto.kernel.UpdateArrived;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** One run of a workflow, with the history an engine would keep. */
final class TestRun {
    /** What a workflow's runs share: its retries and its restarts. */
    static final class Chain {
        /** Null for no limit. */
        Duration timeout;

        /** Null for no limit. */
        Duration runTimeout;

        /** Null for no retries. */
        RetryPolicy policy;

        private TestWorkflowEnvironment.Timer deadline;

        /** Is told how the last run ended. */
        private Consumer<Ended> settled;

        private RunRef parent;
        private OrphanPolicy orphan;
    }

    /**
     * How a run ended.
     *
     * @param problem what the test is to get, or null when there is a result
     */
    record Ended(End end, ByteString result, Failure failure, RuntimeException problem) {
        WorkflowStatus status() {
            return switch (end) {
                case END_COMPLETED -> WorkflowStatus.COMPLETED;
                case END_CANCELLED -> WorkflowStatus.CANCELLED;
                case END_TERMINATED -> WorkflowStatus.TERMINATED;
                case END_TIMED_OUT -> WorkflowStatus.TIMED_OUT;
                default -> WorkflowStatus.FAILED;
            };
        }
    }

    /** A step that history records. */
    private static final class Step {
        final String what;

        /** What the step waits for, or null once it has settled. */
        TestWorkflowEnvironment.Timer pending;

        Step(String what) {
            this.what = what;
        }
    }

    private final TestWorkflowEnvironment env;
    private final Chain chain;
    private final WorkflowDefinition definition;
    private final String workflowId;
    private final String queue;
    private final ByteString input;
    private final int attempt;
    private String runId;

    private final List<Resolution.Builder> history = new ArrayList<>();
    private int seen;

    /** In the order the code took them. */
    private final Map<String, Step> steps = new LinkedHashMap<>();

    private final List<String> patches = new ArrayList<>();
    private final List<String> children = new ArrayList<>();

    /** The events the code waits for. */
    private final List<String> waiting = new ArrayList<>();

    /** What the code keeps with setState. */
    Map<String, ByteString> state = Map.of();

    boolean ready;

    /** Whether it is a retry whose code starts later. It takes events until then. */
    boolean asleep;

    private TestWorkflowEnvironment.Timer timeout;
    Ended ended;

    TestRun(
            TestWorkflowEnvironment env,
            Chain chain,
            WorkflowDefinition definition,
            String workflowId,
            String queue,
            ByteString input,
            int attempt) {
        this.env = env;
        this.chain = chain;
        this.definition = definition;
        this.workflowId = workflowId;
        this.queue = queue;
        this.input = input;
        this.attempt = attempt;
    }

    String name() {
        return definition.name;
    }

    String runId() {
        return runId;
    }

    int historySize() {
        return history.size();
    }

    private Timestamp now() {
        return Timestamp.newBuilder()
                .setSeconds(env.now.getEpochSecond())
                .setNanos(env.now.getNano())
                .build();
    }

    /** Starts the run, whose workflow id is free. Its code starts after {@code delay}. */
    void start(Duration delay) {
        env.started++;
        runId = "test-run-" + env.started;
        env.runs.put(workflowId, this);
        if (chain.timeout != null && chain.deadline == null) {
            chain.deadline =
                    env.after(
                            chain.timeout,
                            () -> env.runs.get(workflowId).timeOut("execution timeout"));
        }
        var started =
                RunStarted.newBuilder()
                        .addInput(Codec.payload(input))
                        .setAttempt(attempt)
                        .setRandomSeed(seed())
                        .setStepIds(StepIdScheme.STEP_ID_SCHEME_KERNEL)
                        .setHistoryLineage(runId);
        if (chain.parent != null) {
            started.setParent(chain.parent);
        }
        asleep = !delay.isZero();
        give("", Resolution.newBuilder().setStarted(started));
        if (asleep) {
            env.after(delay, this::begin);
        } else {
            begin();
        }
    }

    private void begin() {
        if (ended != null) {
            return;
        }
        asleep = false;
        Timestamp now = now();
        history.get(0).getStartedBuilder().setStartedAt(now);
        history.forEach(resolution -> resolution.setAt(now));
        if (chain.runTimeout != null) {
            timeout = env.after(chain.runTimeout, () -> timeOut("run timeout"));
        }
        wake();
    }

    /** The same on every run of the test. */
    private ByteString seed() {
        try {
            return ByteString.copyFrom(
                    MessageDigest.getInstance("SHA-256")
                            .digest((workflowId + "/" + runId).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("every Java has SHA-256", e);
        }
    }

    private void timeOut(String what) {
        end(
                End.END_TIMED_OUT,
                failure(FailureCode.FAILURE_CODE_TIMED_OUT, "the workflow ran past its " + what));
    }

    private static Failure failure(FailureCode code, String message) {
        return Failure.newBuilder().setCode(code).setMessage(message).build();
    }

    /** Has the run's code go on. */
    private void wake() {
        if (!ready && !asleep) {
            ready = true;
            env.ready.add(this);
        }
    }

    private void record(String stepId, Resolution.Builder resolution) {
        history.add(resolution.setStepId(stepId).setAt(now()).setSequence(history.size() + 1));
    }

    /** Records something that the code is to go on from. */
    void give(String stepId, Resolution.Builder resolution) {
        if (ended == null) {
            record(stepId, resolution);
            wake();
        }
    }

    private RunRef ref() {
        return RunRef.newBuilder()
                .setWorkflowId(workflowId)
                .setRunId(runId)
                .setWorkflowType(name())
                .setTaskQueue(queue)
                .setNamespace("default")
                .build();
    }

    /** The run's whole history, for its code to run from the start. */
    private RunActivation.Builder activation() {
        var activation =
                RunActivation.newBuilder()
                        .setActivationId(ByteString.copyFromUtf8("test"))
                        .setRun(ref())
                        .addAllRecordedPatches(patches)
                        .addAllRecordedSteps(steps.keySet());
        for (int i = 0; i < history.size(); i++) {
            activation.addResolutions(history.get(i).setReplaying(i < seen));
        }
        return activation;
    }

    /** Runs the code again to answer a query. It is null when the code gave no answer. */
    QueryAnswer ask(QueryAsked query) {
        var result = env.runner.answer(activation().addQueries(query).build());
        return result.getQueriesCount() == 0 ? null : result.getQueries(0);
    }

    /**
     * Runs the code again with an update, and keeps the update if it was applied. It is null when
     * the code gave no answer.
     */
    UpdateAnswer update(UpdateArrived update) {
        RunActivationResult result = activate(update);
        return result.getUpdatesCount() == 0 ? null : result.getUpdates(0);
    }

    /**
     * Runs the code from the start and does what it asks for.
     *
     * @param update null for none
     */
    RunActivationResult activate(UpdateArrived update) {
        if (ended != null) {
            return RunActivationResult.getDefaultInstance();
        }
        var activation = activation();
        if (update != null) {
            // One with no time is new; the others are applied again.
            activation.addResolutions(Resolution.newBuilder().setUpdate(update));
        }
        var kept = new HashMap<String, ByteString>();
        RunActivationResult result = env.runner.answer(activation.build(), kept);
        seen = history.size();
        state = kept;
        if (update != null && result.getUpdatesCount() > 0 && !result.getUpdates(0).hasRejected()) {
            record("", Resolution.newBuilder().setUpdate(update));
            seen++;
        }
        if (result.hasProtocolError()) {
            fail(result.getProtocolError().getMessage());
            return result;
        }
        List<Command> commands =
                result.hasWorkflowFailed()
                        ? result.getCallsBeforeFailure().getCommandsList()
                        : result.getCommands().getCommandsList();
        String changed = changed(commands);
        if (changed != null) {
            fail(changed);
            return result;
        }
        waiting.clear();
        for (Command command : commands) {
            follow(command);
            if (ended != null) {
                return result;
            }
        }
        if (result.hasWorkflowFailed()) {
            end(End.END_FAILED, result.getWorkflowFailed());
        }
        return result;
    }

    /** A command's step and what it does, or null for one that is not a step. */
    private static Map.Entry<String, String> identity(Command command) {
        return switch (command.getWhatCase()) {
            case RUN_TASK ->
                    Map.entry(
                            command.getStepId(),
                            "task \"" + command.getRunTask().getTaskType() + "\"");
            case START_TIMER -> Map.entry(command.getStepId(), "a timer");
            case RECORD_VALUE -> Map.entry(command.getStepId(), "a call of execute");
            case START_CHILD ->
                    Map.entry(
                            "child:" + command.getStartChild().getWorkflowId(),
                            "child workflow \"" + command.getStartChild().getWorkflowType() + "\"");
            default -> null;
        };
    }

    /** How the code's steps differ from those it took before, or null. */
    private String changed(List<Command> commands) {
        var now = new HashMap<String, String>();
        for (Command command : commands) {
            var identity = identity(command);
            if (identity != null) {
                now.put(identity.getKey(), identity.getValue());
            }
        }
        for (var step : steps.entrySet()) {
            String before = step.getValue().what;
            String after = now.getOrDefault(step.getKey(), "nothing");
            if (!before.equals(after)) {
                return "workflow \""
                        + name()
                        + "\" is not deterministic: run again on the same history, it called "
                        + after
                        + " where it had called "
                        + before
                        + ". Take time and random values from the context, and read anything else"
                        + " in a task or in ctx.execute";
            }
        }
        return null;
    }

    /** Does what one command asks. */
    private void follow(Command command) {
        var identity = identity(command);
        String id = identity == null ? "" : identity.getKey();
        if (identity != null) {
            Step known = steps.get(id);
            if (known != null) {
                if (command.getSatisfied() && known.pending != null) {
                    // The code no longer waits for it.
                    known.pending.stop();
                    known.pending = null;
                }
                return;
            }
            if (command.getSatisfied()) {
                return;
            }
            steps.put(id, new Step(identity.getValue()));
        }
        switch (command.getWhatCase()) {
            case RUN_TASK -> runTask(id, command.getRunTask(), 1);
            case START_TIMER ->
                    later(
                            id,
                            Times.of(command.getStartTimer().getDuration()),
                            () ->
                                    settle(
                                            id,
                                            Resolution.newBuilder()
                                                    .setTimer(TimerElapsed.getDefaultInstance())));
            case RECORD_VALUE -> {
                // The code has the value already.
                record(
                        id,
                        Resolution.newBuilder()
                                .setStep(
                                        StepSettled.newBuilder()
                                                .setOutcome(
                                                        command.getRecordValue().getOutcome())));
                seen = history.size();
            }
            case START_CHILD -> startChild(id, command.getStartChild());
            case CANCEL_CHILD -> {
                TestRun child = env.runs.get(command.getCancelChild().getStepId());
                if (child != null) {
                    child.cancel();
                }
            }
            case SEND_EVENT -> {
                var event = command.getSendEvent();
                env.sendEvent(event.getWorkflowId(), event.getName(), event.getPayload());
            }
            case AWAIT_EVENT -> {
                if (!command.getSatisfied()) {
                    waiting.add(command.getAwaitEvent().getName());
                }
            }
            case PATCH -> {
                var patch = command.getPatch();
                if (patch.getTaken() && !patches.contains(patch.getPatchId())) {
                    patches.add(patch.getPatchId());
                }
            }
            case COMPLETE_RUN ->
                    end(
                            new Ended(
                                    End.END_COMPLETED,
                                    command.getCompleteRun().getResult().getData(),
                                    null,
                                    null));
            case END_CANCELLED ->
                    end(
                            End.END_CANCELLED,
                            failure(
                                    FailureCode.FAILURE_CODE_CANCELLED,
                                    "the workflow was cancelled"));
            case RESTART_FRESH -> restart(command.getRestartFresh());
            default -> {
                // Nothing that a test sees.
            }
        }
    }

    /** Has a step wait. */
    private void later(String id, Duration delay, Runnable action) {
        steps.get(id).pending = env.after(delay, action);
    }

    /** Records how a step ended. */
    private void settle(String id, Resolution.Builder resolution) {
        steps.get(id).pending = null;
        give(id, resolution);
    }

    /** How long to wait before the attempt after this one, or null when there is none. */
    private static Duration retryAfter(RetryPolicy policy, int attempt, Failure failure) {
        if (policy == null
                || failure.getNonRetryable()
                || policy.getMaxAttempts() > 0 && attempt >= policy.getMaxAttempts()
                || !failure.getErrorType().isEmpty()
                        && policy.getNeverRetryTypesList().contains(failure.getErrorType())) {
            return null;
        }
        double millis =
                Times.of(policy.getFirstDelay()).toMillis()
                        * Math.pow(Math.max(policy.getDelayMultiplier(), 1), attempt - 1);
        long longest = Times.of(policy.getMaxDelay()).toMillis();
        return Duration.ofMillis((long) (longest > 0 ? Math.min(millis, longest) : millis));
    }

    private static ByteString first(List<Payload> input) {
        return input.isEmpty() ? ByteString.EMPTY : input.get(0).getData();
    }

    private void runTask(String id, RunTask task, int attempt) {
        String name = task.getTaskType();
        Consumer<Outcome> settle =
                outcome ->
                        settle(
                                id,
                                Resolution.newBuilder()
                                        .setStep(
                                                StepSettled.newBuilder()
                                                        .setOutcome(
                                                                outcome.toBuilder()
                                                                        .setAttempts(attempt))));
        if (name.startsWith("__orcher_")) {
            settle.accept(sessionTask(name, id, task.getTaskQueue()));
            return;
        }
        Mock<?, ?> mock = env.mock("task", name);
        Outcome outcome = mock == null ? null : mock.call(first(task.getInputList()));
        if (outcome == null) {
            settle.accept(
                    notMocked(
                            "task \""
                                    + name
                                    + "\" has no mock; say what it answers with mockTask"));
            return;
        }
        later(
                id,
                mock.delay(),
                () -> {
                    Duration wait =
                            outcome.hasFailure()
                                    ? retryAfter(
                                            task.getRetryPolicy(), attempt, outcome.getFailure())
                                    : null;
                    if (wait == null) {
                        settle.accept(outcome);
                    } else {
                        later(id, wait, () -> runTask(id, task, attempt + 1));
                    }
                });
    }

    private static Outcome notMocked(String message) {
        return failed("NotMocked", message);
    }

    private static Outcome failed(String errorType, String message) {
        return Outcome.newBuilder()
                .setEnd(End.END_FAILED)
                .setFailure(
                        Failure.newBuilder()
                                .setMessage(message)
                                .setErrorType(errorType)
                                .setNonRetryable(true)
                                .setCode(FailureCode.FAILURE_CODE_APPLICATION))
                .build();
    }

    /** Answers the tasks that workers run themselves for a session. */
    private Outcome sessionTask(String name, String id, String queue) {
        Map<String, String> answer =
                name.equals("__orcher_create_session")
                        ? Map.of(
                                "session_id",
                                runId + "_" + id,
                                "session_queue",
                                queue + "__session__test",
                                "worker_identity",
                                "test",
                                "state",
                                "Open")
                        : Map.of();
        return Outcome.newBuilder()
                .setEnd(End.END_COMPLETED)
                .setValue(
                        Codec.payload(new Codec(Codec.DEFAULT_MAPPER).encode(answer, "a session")))
                .build();
    }

    private void startChild(String id, StartChild start) {
        String name = start.getWorkflowType();
        String childId = start.getWorkflowId();
        children.add(childId);
        BiConsumer<String, Outcome> settle =
                (childRunId, outcome) ->
                        settle(
                                id,
                                Resolution.newBuilder()
                                        .setChild(
                                                ChildSettled.newBuilder()
                                                        .setChildWorkflowId(childId)
                                                        .setChildRunId(childRunId)
                                                        .setOutcome(
                                                                outcome.toBuilder()
                                                                        .setAttempts(1))));
        Mock<?, ?> mock = env.mock("child workflow", name);
        if (mock != null && mock.hasAnswer()) {
            Outcome outcome = mock.call(first(start.getInputList()));
            childStarted(id, childId, "mocked");
            later(id, mock.delay(), () -> settle.accept("mocked", outcome));
            return;
        }
        WorkflowDefinition code = env.workflow(name);
        if (code == null) {
            settle.accept(
                    "",
                    notMocked(
                            "child workflow \""
                                    + name
                                    + "\" has no code here and no mock; say what it answers with"
                                    + " mockChildWorkflow"));
            return;
        }
        TestRun open = env.runs.get(childId);
        if (open != null && open.ended == null) {
            settle.accept(
                    "",
                    failed(
                            "ChildWorkflowIdInUse",
                            "a workflow with the id \"" + childId + "\" is running"));
            return;
        }
        var its = new Chain();
        its.timeout = start.hasExecutionTimeout() ? Times.of(start.getExecutionTimeout()) : null;
        its.policy = start.hasRetryPolicy() ? start.getRetryPolicy() : null;
        its.parent = ref();
        its.orphan = start.getOrphanPolicy();
        its.settled =
                how -> {
                    var outcome = Outcome.newBuilder().setEnd(how.end());
                    if (how.end() == End.END_COMPLETED) {
                        outcome.setValue(Codec.payload(how.result()));
                    } else {
                        outcome.setFailure(how.failure());
                    }
                    settle.accept(env.runs.get(childId).runId, outcome.build());
                };
        var child =
                new TestRun(
                        env,
                        its,
                        code,
                        childId,
                        start.getTaskQueue(),
                        first(start.getInputList()),
                        1);
        child.start(Duration.ZERO);
        childStarted(id, childId, child.runId);
    }

    private void childStarted(String id, String childId, String childRunId) {
        give(
                id,
                Resolution.newBuilder()
                        .setChildStarted(
                                ChildStarted.newBuilder()
                                        .setChildWorkflowId(childId)
                                        .setChildRunId(childRunId)));
    }

    void cancel() {
        give("", Resolution.newBuilder().setCancel(CancelAsked.newBuilder().setRequestedAt(now())));
    }

    /** Ends what the run waits for and what times it. */
    private void stop() {
        for (Step step : steps.values()) {
            if (step.pending != null) {
                step.pending.stop();
                step.pending = null;
            }
        }
        if (timeout != null) {
            timeout.stop();
        }
    }

    private void restart(RestartFresh restart) {
        WorkflowDefinition next = definition;
        String name = restart.getWorkflowType();
        if (!name.isEmpty() && !name.equals(name())) {
            next = env.workflow(name);
            if (next == null) {
                fail(
                        "workflow \""
                                + name()
                                + "\" restarted as \""
                                + name
                                + "\", which has no code here");
                return;
            }
        }
        if (restart.hasRetryPolicy()) {
            chain.policy = restart.getRetryPolicy();
        }
        ended = new Ended(End.END_COMPLETED, ByteString.EMPTY, null, null);
        stop();
        new TestRun(
                        env,
                        chain,
                        next,
                        workflowId,
                        restart.getTaskQueue().isEmpty() ? queue : restart.getTaskQueue(),
                        first(restart.getInputList()),
                        1)
                .start(Duration.ZERO);
    }

    /** Ends the run for a mistake that a test is to be told of. */
    void fail(String message) {
        end(
                new Ended(
                        End.END_FAILED,
                        ByteString.EMPTY,
                        failure(FailureCode.FAILURE_CODE_NON_DETERMINISM, message).toBuilder()
                                .setNonRetryable(true)
                                .build(),
                        new IllegalStateException(message)));
    }

    void terminate(String reason) {
        end(End.END_TERMINATED, failure(FailureCode.FAILURE_CODE_TERMINATED, reason));
    }

    void end(End end, Failure failure) {
        Duration wait = end == End.END_FAILED ? retryAfter(chain.policy, attempt, failure) : null;
        var code =
                switch (end) {
                    case END_CANCELLED -> ErrorCode.WORKFLOW_CANCELED;
                    case END_TERMINATED -> ErrorCode.WORKFLOW_TERMINATED;
                    case END_TIMED_OUT -> ErrorCode.WORKFLOW_TIMEOUT;
                    default -> ErrorCode.WORKFLOW_EXECUTION_FAILED;
                };
        var how =
                new Ended(
                        end,
                        ByteString.EMPTY,
                        failure,
                        new WorkflowException(code, failure.getMessage(), workflowId, runId));
        if (wait == null) {
            end(how);
            return;
        }
        ended = how;
        stop();
        new TestRun(env, chain, definition, workflowId, queue, input, attempt + 1).start(wait);
    }

    /** Ends the run, and the workflow with it. */
    private void end(Ended how) {
        ended = how;
        stop();
        if (chain.deadline != null) {
            chain.deadline.stop();
        }
        for (String id : children) {
            TestRun child = env.runs.get(id);
            if (child == null
                    || child.ended != null
                    || child.chain.parent == null
                    || !child.chain.parent.getRunId().equals(runId)) {
                continue;
            }
            switch (child.chain.orphan) {
                case ORPHAN_POLICY_ABANDON -> {}
                case ORPHAN_POLICY_TERMINATE ->
                        child.end(
                                End.END_TERMINATED,
                                failure(FailureCode.FAILURE_CODE_TERMINATED, "its parent ended"));
                default -> child.cancel();
            }
        }
        if (chain.settled != null) {
            chain.settled.accept(how);
        }
    }

    /** What the run waits for, when nothing is left that could end the wait. */
    String stuck() {
        if (!waiting.isEmpty()) {
            return "workflow \""
                    + name()
                    + "\" waits for the event \""
                    + String.join("\", \"", waiting)
                    + "\", and nothing is left that sends it. Start the workflow with startWorkflow"
                    + " and send the event with sendEvent before asking for the result";
        }
        for (String id : children) {
            TestRun child = env.runs.get(id);
            if (child != null && child.ended == null) {
                return "workflow \"" + name() + "\" waits for its child: " + child.stuck();
            }
        }
        return "workflow \"" + name() + "\" waits, and nothing is left that could end the wait";
    }
}
