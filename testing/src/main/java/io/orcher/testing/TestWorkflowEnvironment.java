package io.orcher.testing;

import static io.orcher.WorkflowIdReusePolicy.REJECT_DUPLICATE;

import com.google.protobuf.ByteString;
import io.orcher.ErrorCode;
import io.orcher.StartWorkflowOptions;
import io.orcher.TaskRef;
import io.orcher.WorkflowException;
import io.orcher.WorkflowIdReusePolicy;
import io.orcher.WorkflowRef;
import io.orcher.WorkflowStatus;
import io.orcher.internal.Codec;
import io.orcher.internal.Registry;
import io.orcher.internal.Registry.Definition;
import io.orcher.internal.Registry.WorkflowDefinition;
import io.orcher.internal.RetryPolicies;
import io.orcher.internal.WorkflowRunner;
import io.orcher.internal.proto.kernel.EventArrived;
import io.orcher.internal.proto.kernel.Payload;
import io.orcher.internal.proto.kernel.Resolution;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs workflows in memory. Tasks do not run: each one that a workflow calls is given an answer
 * with {@link #mockTask}.
 *
 * <pre>{@code
 * var env = new TestWorkflowEnvironment();
 * env.mockTask(Orders::sendConfirmation).returns("sent");
 *
 * assertEquals("sent", env.executeWorkflow(Orders::confirmOrder, new Order("1")));
 * }</pre>
 *
 * <p>The environment keeps a clock of its own, so a workflow that sleeps for a week takes no time
 * to test. Workflow code runs again from its start at every step, as it may on a worker, so code
 * that is not deterministic fails its test.
 *
 * <p>One thread uses it.
 */
@SuppressWarnings("overloads") // only a lambda is ambiguous, and those are refused
public final class TestWorkflowEnvironment {
    private static final StartWorkflowOptions DEFAULTS = StartWorkflowOptions.taskQueue("test");

    /** How often one call runs workflow code before it is taken to go on for ever. */
    private static final int MAX_STEPS = 10_000;

    final Codec codec;
    final Registry registry = Registry.load();
    final WorkflowRunner runner;
    Instant now = Instant.now();

    /** What answers for tasks and child workflows, by kind and name. */
    private final Map<String, Mock<?, ?>> mocks = new HashMap<>();

    /** The latest run of each workflow id. */
    final Map<String, TestRun> runs = new HashMap<>();

    int started;

    /** The runs with something new for their code. */
    final Queue<TestRun> ready = new ArrayDeque<>();

    /** What happens later, soonest first. */
    private final List<Timer> due = new ArrayList<>();

    private boolean working;
    private int steps;

    /** An environment whose clock starts now. */
    public TestWorkflowEnvironment() {
        this(Codec.DEFAULT_MAPPER);
    }

    /** An environment that reads and writes values as workers with this mapper do. */
    public TestWorkflowEnvironment(JsonMapper mapper) {
        codec = new Codec(mapper);
        runner =
                new WorkflowRunner(
                        registry.workflows(),
                        registry.queries().stream().filter(Definition::runsHere).toList(),
                        registry.updates().stream().filter(Definition::runsHere).toList(),
                        registry,
                        List.of(),
                        codec,
                        List.of(),
                        null);
    }

    /** Something that happens at a time of the environment's clock. */
    static final class Timer {
        private final Instant at;
        private final Runnable action;
        private boolean stopped;

        private Timer(Instant at, Runnable action) {
            this.at = at;
            this.action = action;
        }

        void stop() {
            stopped = true;
        }
    }

    Timer after(Duration delay, Runnable action) {
        var timer = new Timer(delay.isNegative() ? now : now.plus(delay), action);
        int i = 0;
        // After those due at the same time.
        while (i < due.size() && !due.get(i).at.isAfter(timer.at)) {
            i++;
        }
        due.add(i, timer);
        return timer;
    }

    /** The timer due first, or null. */
    private Timer next() {
        due.removeIf(timer -> timer.stopped);
        return due.isEmpty() ? null : due.get(0);
    }

    /** The time on the environment's clock. */
    public Instant currentTime() {
        return now;
    }

    /**
     * Sets the clock, for a workflow that reads the time. Set it before anything starts: it wakes
     * nothing.
     */
    public void setCurrentTime(Instant time) {
        now = time;
    }

    /** Moves the clock on and runs what comes due. */
    public void advanceTime(Duration duration) {
        Instant until = now.plus(duration);
        steps = 0;
        work();
        for (Timer timer = next(); timer != null && !timer.at.isAfter(until); timer = next()) {
            fire(timer);
        }
        if (now.isBefore(until)) {
            now = until;
        }
    }

    private void fire(Timer timer) {
        due.remove(timer);
        if (now.isBefore(timer.at)) {
            now = timer.at;
        }
        timer.action.run();
        work();
    }

    /** Runs workflow code until all of it waits, and whatever is due now. */
    void work() {
        if (working) {
            return; // a mock's answer called this; the work under way goes on
        }
        working = true;
        try {
            while (true) {
                TestRun run = ready.poll();
                if (run != null) {
                    run.ready = false;
                    if (++steps > MAX_STEPS) {
                        ready.clear();
                        run.fail(
                                "workflow \""
                                        + run.name()
                                        + "\" ran "
                                        + MAX_STEPS
                                        + " times and goes on; it may restart or wait for ever");
                        return;
                    }
                    run.activate(null);
                    continue;
                }
                Timer timer = next();
                if (timer == null || timer.at.isAfter(now)) {
                    return;
                }
                due.remove(timer);
                timer.action.run();
            }
        } finally {
            working = false;
        }
    }

    /** Runs a workflow to its end, moving the clock on whenever everything waits for it. */
    TestRun finish(String workflowId) {
        steps = 0;
        work();
        while (runs.get(workflowId).ended == null) {
            Timer timer = next();
            if (timer == null) {
                throw new IllegalStateException(runs.get(workflowId).stuck());
            }
            fire(timer);
        }
        return runs.get(workflowId);
    }

    void sendEvent(String workflowId, String name, Payload value) {
        TestRun run = runs.get(workflowId);
        if (run != null) {
            run.give(
                    "",
                    Resolution.newBuilder()
                            .setEvent(
                                    EventArrived.newBuilder()
                                            .setEventId("event-" + run.historySize())
                                            .setName(name)
                                            .setPayload(value)));
        }
    }

    /** The code of a workflow, or null when it has none here. */
    WorkflowDefinition workflow(String name) {
        return registry.workflows().stream()
                .filter(d -> d.runsHere() && d.name.equals(name))
                .findFirst()
                .orElse(null);
    }

    Mock<?, ?> mock(String kind, String name) {
        return mocks.get(kind + " " + name);
    }

    @SuppressWarnings("unchecked") // the processor took both types from one method
    private <I, O> Mock<I, O> mock(String kind, Definition definition) {
        return (Mock<I, O>)
                mocks.computeIfAbsent(
                        kind + " " + definition.name,
                        key -> new Mock<I, O>(codec, definition, kind));
    }

    /** Checks that an id can start again, and ends its earlier run if that is asked for. */
    private static void reuse(TestRun earlier, String id, WorkflowIdReusePolicy policy) {
        boolean open = earlier.ended == null;
        boolean allowed =
                switch (policy) {
                    case ALLOW_DUPLICATE -> !open;
                    case ALLOW_DUPLICATE_FAILED_ONLY ->
                            !open && earlier.ended.status() != WorkflowStatus.COMPLETED;
                    case REJECT_DUPLICATE -> false;
                    case TERMINATE_IF_RUNNING -> true;
                };
        if (!allowed) {
            throw new WorkflowException(
                    ErrorCode.WORKFLOW_ALREADY_EXISTS,
                    open
                            ? "a workflow with this id is running"
                            : "a workflow with this id has run, and the start allows no other",
                    id,
                    earlier.runId());
        }
        if (open) {
            earlier.terminate("another workflow was started with its id");
        }
    }

    private <O> TestWorkflowHandle<O> start(
            WorkflowRef workflow, Object input, StartWorkflowOptions options) {
        WorkflowDefinition definition = registry.workflow(workflow);
        String what = "workflow \"" + definition.name + "\"";
        if (!definition.runsHere()) {
            throw new IllegalArgumentException(what + " has no code here: another program runs it");
        }
        ByteString data = codec.encode(input, "the input of " + what);
        String id = options.workflowId().orElse("test-workflow-" + (started + 1));
        TestRun earlier = runs.get(id);
        if (earlier != null) {
            reuse(earlier, id, options.workflowIdReusePolicy().orElse(REJECT_DUPLICATE));
        }
        steps = 0;
        var chain = new TestRun.Chain();
        chain.timeout = options.workflowExecutionTimeout().orElse(null);
        chain.runTimeout = options.workflowRunTimeout().orElse(null);
        chain.policy = options.retryPolicy().map(p -> RetryPolicies.of(p).build()).orElse(null);
        new TestRun(this, chain, definition, id, options.taskQueue(), data, 1).start(Duration.ZERO);
        work();
        return new TestWorkflowHandle<>(this, id, definition.output());
    }

    /**
     * Runs a workflow to its end and returns its result, moving the clock on whenever all waits for
     * it.
     */
    public <I, O> O executeWorkflow(WorkflowRef.Function<I, O> workflow, I input) {
        return this.<O>start(workflow, input, DEFAULTS).result();
    }

    /**
     * Runs a workflow that returns nothing to its end, moving the clock on whenever all waits for
     * it.
     */
    public <I> void executeWorkflow(WorkflowRef.Action<I> workflow, I input) {
        this.<Void>start(workflow, input, DEFAULTS).result();
    }

    /**
     * Runs a workflow that takes nothing to its end and returns its result, moving the clock on
     * whenever all waits for it.
     */
    public <O> O executeWorkflow(WorkflowRef.NoInputFunction<O> workflow) {
        return this.<O>start(workflow, null, DEFAULTS).result();
    }

    /**
     * Runs a workflow that takes and returns nothing to its end, moving the clock on whenever all
     * waits for it.
     */
    public void executeWorkflow(WorkflowRef.NoInputAction workflow) {
        this.<Void>start(workflow, null, DEFAULTS).result();
    }

    /** Starts a workflow and runs it until it waits. The clock doesn't move. */
    public <I, O> TestWorkflowHandle<O> startWorkflow(
            WorkflowRef.Function<I, O> workflow, I input) {
        return start(workflow, input, DEFAULTS);
    }

    /**
     * Starts a workflow and runs it until it waits. The clock doesn't move, so the test can send
     * events, ask queries or move the clock itself before it asks for the result.
     *
     * @param options the cron schedule, the task timeout and the priority are ignored. An id starts
     *     once unless the id reuse policy allows another run
     */
    public <I, O> TestWorkflowHandle<O> startWorkflow(
            WorkflowRef.Function<I, O> workflow, I input, StartWorkflowOptions options) {
        return start(workflow, input, options);
    }

    /**
     * Starts a workflow that returns nothing and runs it until it waits. The clock doesn't move.
     */
    public <I> TestWorkflowHandle<Void> startWorkflow(WorkflowRef.Action<I> workflow, I input) {
        return start(workflow, input, DEFAULTS);
    }

    /**
     * Starts a workflow that returns nothing and runs it until it waits. The clock doesn't move, so
     * the test can send events, ask queries or move the clock itself before it asks for the result.
     *
     * @param options the cron schedule, the task timeout and the priority are ignored. An id starts
     *     once unless the id reuse policy allows another run
     */
    public <I> TestWorkflowHandle<Void> startWorkflow(
            WorkflowRef.Action<I> workflow, I input, StartWorkflowOptions options) {
        return start(workflow, input, options);
    }

    /** Starts a workflow that takes nothing and runs it until it waits. The clock doesn't move. */
    public <O> TestWorkflowHandle<O> startWorkflow(WorkflowRef.NoInputFunction<O> workflow) {
        return start(workflow, null, DEFAULTS);
    }

    /**
     * Starts a workflow that takes nothing and runs it until it waits. The clock doesn't move, so
     * the test can send events, ask queries or move the clock itself before it asks for the result.
     *
     * @param options the cron schedule, the task timeout and the priority are ignored. An id starts
     *     once unless the id reuse policy allows another run
     */
    public <O> TestWorkflowHandle<O> startWorkflow(
            WorkflowRef.NoInputFunction<O> workflow, StartWorkflowOptions options) {
        return start(workflow, null, options);
    }

    /**
     * Starts a workflow that takes and returns nothing and runs it until it waits. The clock
     * doesn't move.
     */
    public TestWorkflowHandle<Void> startWorkflow(WorkflowRef.NoInputAction workflow) {
        return start(workflow, null, DEFAULTS);
    }

    /**
     * Starts a workflow that takes and returns nothing and runs it until it waits. The clock
     * doesn't move, so the test can send events, ask queries or move the clock itself before it
     * asks for the result.
     *
     * @param options the cron schedule, the task timeout and the priority are ignored. An id starts
     *     once unless the id reuse policy allows another run
     */
    public TestWorkflowHandle<Void> startWorkflow(
            WorkflowRef.NoInputAction workflow, StartWorkflowOptions options) {
        return start(workflow, null, options);
    }

    /**
     * Says what a task answers with, in place of its code. A failure is retried as the call's retry
     * policy says, which asks the mock again. A task with no answer fails the workflow's call.
     */
    public <I, O> Mock<I, O> mockTask(TaskRef.Function<I, O> task) {
        return mock("task", registry.task(task));
    }

    /** Says what a task answers with. */
    public <I> Mock<I, Void> mockTask(TaskRef.Action<I> task) {
        return mock("task", registry.task(task));
    }

    /** Says what a task answers with. */
    public <O> Mock<Void, O> mockTask(TaskRef.NoInputFunction<O> task) {
        return mock("task", registry.task(task));
    }

    /** Says what a task answers with. */
    public Mock<Void, Void> mockTask(TaskRef.NoInputAction task) {
        return mock("task", registry.task(task));
    }

    /** Says what a task answers with. */
    public <T, I, O> Mock<I, O> mockTask(TaskRef.Method<T, I, O> task) {
        return mock("task", registry.task(task));
    }

    /** Says what a task answers with. */
    public <T, I> Mock<I, Void> mockTask(TaskRef.ActionMethod<T, I> task) {
        return mock("task", registry.task(task));
    }

    /** Says what a task answers with. */
    public <T, O> Mock<Void, O> mockTask(TaskRef.NoInputMethod<T, O> task) {
        return mock("task", registry.task(task));
    }

    /** Says what a task answers with. */
    public <T> Mock<Void, Void> mockTask(TaskRef.NoInputActionMethod<T> task) {
        return mock("task", registry.task(task));
    }

    /**
     * Says what a workflow answers with when another has it as a child. A child with no answer runs
     * its own code.
     */
    public <I, O> Mock<I, O> mockChildWorkflow(WorkflowRef.Function<I, O> workflow) {
        return mock("child workflow", registry.workflow(workflow));
    }

    /** Says what a workflow answers with. */
    public <I> Mock<I, Void> mockChildWorkflow(WorkflowRef.Action<I> workflow) {
        return mock("child workflow", registry.workflow(workflow));
    }

    /** Says what a workflow answers with. */
    public <O> Mock<Void, O> mockChildWorkflow(WorkflowRef.NoInputFunction<O> workflow) {
        return mock("child workflow", registry.workflow(workflow));
    }

    /** Says what a workflow answers with. */
    public Mock<Void, Void> mockChildWorkflow(WorkflowRef.NoInputAction workflow) {
        return mock("child workflow", registry.workflow(workflow));
    }

    /** Says what a workflow answers with. */
    public <T, I, O> Mock<I, O> mockChildWorkflow(WorkflowRef.Method<T, I, O> workflow) {
        return mock("child workflow", registry.workflow(workflow));
    }

    /** Says what a workflow answers with. */
    public <T, I> Mock<I, Void> mockChildWorkflow(WorkflowRef.ActionMethod<T, I> workflow) {
        return mock("child workflow", registry.workflow(workflow));
    }

    /** Says what a workflow answers with. */
    public <T, O> Mock<Void, O> mockChildWorkflow(WorkflowRef.NoInputMethod<T, O> workflow) {
        return mock("child workflow", registry.workflow(workflow));
    }

    /** Says what a workflow answers with. */
    public <T> Mock<Void, Void> mockChildWorkflow(WorkflowRef.NoInputActionMethod<T> workflow) {
        return mock("child workflow", registry.workflow(workflow));
    }
}
