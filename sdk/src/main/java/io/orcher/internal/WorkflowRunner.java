package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.Interceptor;
import io.orcher.TaskRef;
import io.orcher.WorkflowContext;
import io.orcher.internal.Registry.HandlerDefinition;
import io.orcher.internal.Registry.TaskDefinition;
import io.orcher.internal.Registry.WorkflowDefinition;
import io.orcher.internal.proto.kernel.ProtocolErrorKind;
import io.orcher.internal.proto.kernel.Resolution;
import io.orcher.internal.proto.kernel.RunActivation;
import io.orcher.internal.proto.kernel.RunActivationResult;
import io.orcher.internal.proto.kernel.RunRef;
import io.orcher.internal.proto.kernel.RunStarted;
import io.orcher.internal.proto.kernel.StepIdScheme;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Runs workflow activations. */
public final class WorkflowRunner {
    private static final System.Logger LOG = System.getLogger("io.orcher.Worker");

    private final Map<String, WorkflowDefinition> workflows = new HashMap<>();

    /** What answers queries and updates, by name, of every workflow. */
    final Map<String, HandlerDefinition> queries = new HashMap<>();

    final Map<String, HandlerDefinition> updates = new HashMap<>();

    /** What the program defines, to find the tasks that workflows call. */
    final Registry registry;

    /** The tasks this worker's plugins run, by name, for their options. */
    private final Map<String, TaskDefinition> pluginTasks = new HashMap<>();

    final Codec codec;
    private final Within<WorkflowContext> within;
    final StepNames stepNames;

    /** Takes an activation's progress; null keeps it. */
    final Consumer<RunActivationResult> checkpoint;

    /**
     * How long workflow code may run without waiting. Code past it is taken to be blocked on
     * something that ORCHER does not know about.
     */
    final Duration stuckAfter;

    /** The runs whose code waits here between activations, by run id. */
    private final Map<String, Run> held = new ConcurrentHashMap<>();

    public WorkflowRunner(
            Collection<WorkflowDefinition> workflows,
            Collection<HandlerDefinition> queries,
            Collection<HandlerDefinition> updates,
            Registry registry,
            Collection<TaskDefinition> pluginTasks,
            Codec codec,
            List<Interceptor> interceptors,
            Consumer<RunActivationResult> checkpoint) {
        this(
                workflows,
                queries,
                updates,
                registry,
                pluginTasks,
                codec,
                interceptors,
                checkpoint,
                StepNames.KERNEL,
                Duration.ofSeconds(10));
    }

    WorkflowRunner(
            Collection<WorkflowDefinition> workflows,
            Collection<HandlerDefinition> queries,
            Collection<HandlerDefinition> updates,
            Registry registry,
            Collection<TaskDefinition> pluginTasks,
            Codec codec,
            List<Interceptor> interceptors,
            Consumer<RunActivationResult> checkpoint,
            StepNames stepNames,
            Duration stuckAfter) {
        workflows.forEach(definition -> this.workflows.put(definition.name, definition));
        queries.forEach(definition -> this.queries.put(definition.name, definition));
        updates.forEach(definition -> this.updates.put(definition.name, definition));
        this.registry = registry;
        pluginTasks.forEach(definition -> this.pluginTasks.put(definition.name, definition));
        this.codec = codec;
        within = Within.workflows(interceptors);
        this.checkpoint = checkpoint;
        this.stepNames = stepNames;
        this.stuckAfter = stuckAfter;
    }

    /** The task a method reference names, with the options it has on this worker. */
    TaskDefinition task(TaskRef reference) {
        TaskDefinition definition = registry.task(reference);
        return pluginTasks.getOrDefault(definition.name, definition);
    }

    /** Runs an activation. */
    public RunActivationResult answer(RunActivation activation) {
        return answer(activation, null);
    }

    /**
     * Runs an activation.
     *
     * @param state is given what the workflow keeps with setState, unless it is null
     */
    public RunActivationResult answer(RunActivation activation, Map<String, ByteString> state) {
        for (String id : activation.getReleaseRunsList()) {
            drop(held.remove(id));
        }
        Run run = null;
        try {
            run = runFor(activation);
            run.load(activation);
            run.advance();
            run.answerAsked(activation.getQueriesList());
        } catch (Refusal e) {
            // One that is stuck is dropped once its code waits.
            if (run != null && !run.isDropped()) {
                run.drop();
            }
            LOG.log(
                    System.Logger.Level.DEBUG,
                    () ->
                            LogLine.of(
                                    "refused an activation of "
                                            + activation.getRun().getWorkflowId()),
                    e);
            return e.answer(activation);
        }
        boolean hold = activation.getHold() && !run.isEnded() && !run.hasAnsweredUpdates();
        RunActivationResult answer = run.answer();
        if (state != null) {
            state.putAll(run.state);
        }
        if (hold) {
            held.put(run.ref.getRunId(), run);
        } else {
            run.drop();
        }
        return answer;
    }

    /**
     * The run an activation is for: the one held here when it goes on from there, and otherwise a
     * new one that runs its code from the start.
     */
    private Run runFor(RunActivation activation) throws Refusal {
        if (!activation.hasRun()) {
            throw new Refusal("the activation names no run");
        }
        RunRef ref = activation.getRun();
        Run holding = held.remove(ref.getRunId());
        if (activation.getContinues()) {
            if (holding == null || holding.loaded() != activation.getResumesAfter()) {
                drop(holding);
                throw new Refusal(
                        ProtocolErrorKind.PROTOCOL_ERROR_KIND_RUN_NOT_HELD,
                        "this worker does not hold the run where the activation goes on");
            }
            holding.goOn();
            return holding;
        }
        drop(holding);

        WorkflowDefinition definition = workflows.get(ref.getWorkflowType());
        if (definition == null) {
            throw new Refusal("this worker has no workflow \"" + ref.getWorkflowType() + "\"");
        }
        Resolution start =
                activation.getResolutionsList().stream()
                        .filter(Resolution::hasStarted)
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new Refusal(
                                                "the activation does not say how the run started"));
        RunStarted started = start.getStarted();
        Instant at = Times.of(started.hasStartedAt() ? started.getStartedAt() : start.getAt());
        ByteString seed = started.getRandomSeed();
        if (stepNames != StepNames.KERNEL) {
            // Runs from before sdk-core named steps have no seed either.
            seed = ByteString.copyFrom(new byte[Random.SEED_BYTES]);
        } else if (started.getStepIds() != StepIdScheme.STEP_ID_SCHEME_KERNEL) {
            throw new Refusal(
                    ProtocolErrorKind.PROTOCOL_ERROR_KIND_UNSUPPORTED_VERSION,
                    "the run names its steps by "
                            + started.getStepIds()
                            + ", which this SDK cannot replay");
        } else if (seed.size() != Random.SEED_BYTES) {
            throw new Refusal(
                    "the run's random seed is " + seed.size() + " bytes, not " + Random.SEED_BYTES);
        }

        var run = new Run(this, ref, started, new Random(seed), at, start.getReplaying());
        run.startWorkflow(
                () ->
                        definition.invoke(
                                codec,
                                started.getInputList(),
                                new RunContext(run),
                                within,
                                definition.code::run));
        return run;
    }

    private static void drop(Run run) {
        if (run != null) {
            run.drop();
        }
    }

    /** Drops every run held. */
    public void dropAll() {
        for (String id : held.keySet()) {
            drop(held.remove(id));
        }
    }

    int held() {
        return held.size();
    }
}
