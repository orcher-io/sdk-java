package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import io.orcher.Interceptor;
import io.orcher.WorkflowRef;
import io.orcher.internal.proto.kernel.CancelAsked;
import io.orcher.internal.proto.kernel.ChildSettled;
import io.orcher.internal.proto.kernel.Command;
import io.orcher.internal.proto.kernel.End;
import io.orcher.internal.proto.kernel.EventArrived;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.Outcome;
import io.orcher.internal.proto.kernel.Payload;
import io.orcher.internal.proto.kernel.QueryAnswer;
import io.orcher.internal.proto.kernel.QueryAsked;
import io.orcher.internal.proto.kernel.Resolution;
import io.orcher.internal.proto.kernel.RunActivation;
import io.orcher.internal.proto.kernel.RunActivationResult;
import io.orcher.internal.proto.kernel.RunRef;
import io.orcher.internal.proto.kernel.RunStarted;
import io.orcher.internal.proto.kernel.StepIdScheme;
import io.orcher.internal.proto.kernel.StepSettled;
import io.orcher.internal.proto.kernel.TimerElapsed;
import io.orcher.internal.proto.kernel.UpdateAnswer;
import io.orcher.internal.proto.kernel.UpdateArrived;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Plays the engine and sdk-core to one run: it records the calls the code makes and gives it their
 * outcomes.
 */
final class History {
    static final Registry REGISTRY = Registry.load();

    final WorkflowRunner runner;
    final List<RunActivationResult> checkpoints = new ArrayList<>();
    private final String name;
    private final List<Resolution> resolutions = new ArrayList<>();
    private final List<String> recorded = new ArrayList<>();

    /** How many resolutions the run held has been given. */
    private int sent;

    private boolean held;

    <I, O> History(WorkflowRef.Function<I, O> workflow, String input) {
        this(workflow, input, Duration.ofSeconds(10));
    }

    <I, O> History(WorkflowRef.Function<I, O> workflow, String input, Duration stuckAfter) {
        this(workflow, input, stuckAfter, List.of());
    }

    <I, O> History(
            WorkflowRef.Function<I, O> workflow,
            String input,
            Duration stuckAfter,
            List<Interceptor> interceptors) {
        name = REGISTRY.workflow(workflow).name;
        runner =
                new WorkflowRunner(
                        REGISTRY.workflows(),
                        REGISTRY.queries(),
                        REGISTRY.updates(),
                        REGISTRY,
                        List.of(),
                        new Codec(Codec.DEFAULT_MAPPER),
                        interceptors,
                        checkpoints::add,
                        StepNames.KERNEL,
                        stuckAfter);
        resolve(
                "",
                Resolution.newBuilder()
                        .setStarted(
                                RunStarted.newBuilder()
                                        .addInput(json(input))
                                        .setStepIds(StepIdScheme.STEP_ID_SCHEME_KERNEL)
                                        .setHistoryLineage("lineage")
                                        .setRandomSeed(ByteString.copyFrom(new byte[32]))));
    }

    static Payload json(String text) {
        return Codec.payload(ByteString.copyFromUtf8(text));
    }

    private void resolve(String id, Resolution.Builder resolution) {
        int n = resolutions.size() + 1;
        resolutions.add(
                resolution
                        .setStepId(id)
                        .setSequence(n)
                        .setAt(Timestamp.newBuilder().setSeconds(n))
                        .build());
    }

    private void settle(String id, Outcome.Builder outcome) {
        resolve(id, Resolution.newBuilder().setStep(StepSettled.newBuilder().setOutcome(outcome)));
    }

    void complete(String id, String value) {
        settle(
                id,
                Outcome.newBuilder()
                        .setEnd(End.END_COMPLETED)
                        .setAttempts(1)
                        .setValue(json(value)));
    }

    void fail(String id, End end, Failure.Builder failure) {
        settle(id, Outcome.newBuilder().setEnd(end).setAttempts(3).setFailure(failure));
    }

    void event(String name, String value) {
        resolve(
                "",
                Resolution.newBuilder()
                        .setEvent(EventArrived.newBuilder().setName(name).setPayload(json(value))));
    }

    void childEnds(String id, End end, String value) {
        var outcome = Outcome.newBuilder().setEnd(end);
        if (end == End.END_COMPLETED) {
            outcome.setValue(json(value));
        } else {
            outcome.setFailure(Failure.newBuilder().setMessage(value));
        }
        resolve(
                "",
                Resolution.newBuilder()
                        .setChild(
                                ChildSettled.newBuilder()
                                        .setChildWorkflowId(id)
                                        .setChildRunId("run-" + id)
                                        .setOutcome(outcome)));
    }

    /** An update that history does not hold until {@link #recordUpdate}. */
    void update(String name, String args) {
        resolve(
                "",
                Resolution.newBuilder()
                        .setUpdate(
                                UpdateArrived.newBuilder()
                                        .setUpdateId("u")
                                        .setName(name)
                                        .addArgs(json(args))));
        int last = resolutions.size() - 1;
        resolutions.set(last, resolutions.get(last).toBuilder().clearAt().build());
    }

    void recordUpdate() {
        int last = resolutions.size() - 1;
        resolutions.set(
                last,
                resolutions.get(last).toBuilder()
                        .setAt(Timestamp.newBuilder().setSeconds(last + 1))
                        .build());
    }

    void forgetLast() {
        resolutions.remove(resolutions.size() - 1);
    }

    /** Asks queries, each as its name and then its argument, and returns every answer. */
    List<String> ask(String... queries) {
        var activation = activation(true);
        for (String query : queries) {
            String[] parts = query.split(" ", 2);
            activation.addQueries(
                    QueryAsked.newBuilder()
                            .setQueryId(query)
                            .setName(parts[0])
                            .addArgs(json(parts.length > 1 ? parts[1] : "null")));
        }
        RunActivationResult answer = runner.answer(activation.build());
        sent = resolutions.size();
        held = runner.held() == 1;
        did(answer);
        var said = new ArrayList<String>();
        for (QueryAnswer query : answer.getQueriesList()) {
            said.add(
                    query.hasFailure()
                            ? query.getFailure().getMessage()
                            : query.getValue().getData().toStringUtf8());
        }
        for (UpdateAnswer update : answer.getUpdatesList()) {
            said.add(
                    switch (update.getAnswerCase()) {
                        case VALUE -> "did " + update.getValue().getData().toStringUtf8();
                        case REJECTED -> "rejected " + update.getRejected().getMessage();
                        case FAILED -> "failed " + update.getFailed().getMessage();
                        default -> "nothing";
                    });
        }
        return said;
    }

    void fire(String id) {
        resolve(id, Resolution.newBuilder().setTimer(TimerElapsed.getDefaultInstance()));
    }

    void cancel() {
        resolve("", Resolution.newBuilder().setCancel(CancelAsked.getDefaultInstance()));
    }

    /** Says that everything until now was given to the code before. */
    void replayed() {
        resolutions.replaceAll(resolution -> resolution.toBuilder().setReplaying(true).build());
    }

    /** Takes over all that another run's history holds. */
    void copy(History other) {
        resolutions.clear();
        resolutions.addAll(other.resolutions);
        recorded.addAll(other.recorded);
    }

    void record(String... ids) {
        recorded.addAll(List.of(ids));
    }

    RunActivation.Builder activation(boolean hold) {
        var activation =
                RunActivation.newBuilder()
                        .setActivationId(ByteString.copyFromUtf8("a"))
                        .setRun(
                                RunRef.newBuilder()
                                        .setWorkflowId("w")
                                        .setRunId("r")
                                        .setWorkflowType(name)
                                        .setTaskQueue("q"))
                        .addAllRecordedSteps(recorded)
                        .setHold(hold);
        if (hold && held) {
            return activation
                    .setContinues(true)
                    .setResumesAfter(sent)
                    .addAllResolutions(resolutions.subList(sent, resolutions.size()));
        }
        return activation.addAllResolutions(resolutions);
    }

    /** Runs an activation, and expects the code to make these calls. */
    void expect(boolean hold, String... calls) {
        assertEquals(List.of(calls), next(hold));
    }

    /**
     * Runs an activation and returns what the code did: each call as its step, its kind and whether
     * history answered it.
     */
    List<String> next(boolean hold) {
        RunActivationResult answer = runner.answer(activation(hold).build());
        sent = resolutions.size();
        held = hold;
        return did(answer);
    }

    private List<String> did(RunActivationResult answer) {
        assertFalse(answer.hasProtocolError(), () -> answer.getProtocolError().getMessage());
        var did = new ArrayList<String>();
        boolean failed = answer.hasWorkflowFailed();
        for (Command call :
                (failed ? answer.getCallsBeforeFailure() : answer.getCommands())
                        .getCommandsList()) {
            String what =
                    switch (call.getWhatCase()) {
                        case RUN_TASK -> call.getStepId() + " " + call.getRunTask().getTaskType();
                        case COMPLETE_RUN ->
                                "complete "
                                        + call.getCompleteRun()
                                                .getResult()
                                                .getData()
                                                .toStringUtf8();
                        case END_CANCELLED -> "cancelled";
                        default -> call.getStepId();
                    };
            if (call.getSatisfied()) {
                what += " (known)";
            } else if (!call.getStepId().isEmpty() && !recorded.contains(call.getStepId())) {
                recorded.add(call.getStepId());
                if (call.hasRecordValue()) {
                    settle(call.getStepId(), call.getRecordValue().getOutcome().toBuilder());
                }
            }
            did.add(what);
        }
        if (failed) {
            did.add("fail " + answer.getWorkflowFailed().getMessage());
        }
        return did;
    }
}
