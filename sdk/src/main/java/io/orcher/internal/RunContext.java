package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.Action;
import io.orcher.ApplicationException;
import io.orcher.ChildWorkflowCall;
import io.orcher.ChildWorkflowStart;
import io.orcher.Future;
import io.orcher.Handler;
import io.orcher.OrcherException;
import io.orcher.RestartFresh;
import io.orcher.RetryPolicy;
import io.orcher.SessionContext;
import io.orcher.SessionOptions;
import io.orcher.StepFailedException;
import io.orcher.TaskCall;
import io.orcher.TaskFailedException;
import io.orcher.TaskRef;
import io.orcher.TypeOf;
import io.orcher.WorkflowContext;
import io.orcher.WorkflowRandom;
import io.orcher.WorkflowRef;
import io.orcher.WorkflowTime;
import io.orcher.internal.Registry.HandlerDefinition;
import io.orcher.internal.Registry.TaskDefinition;
import io.orcher.internal.proto.kernel.Command;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.Outcome;
import io.orcher.internal.proto.kernel.RateLimit;
import io.orcher.internal.proto.kernel.RunTask;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** The context of a run's code. */
final class RunContext implements WorkflowContext {
    private final Run run;
    private int branches;

    RunContext(Run run) {
        this.run = run;
    }

    // Tasks.

    @Override
    public <I, O> TaskCall<O> executeTask(TaskRef.Function<I, O> task, I input) {
        return call(task, input);
    }

    @Override
    public <I> TaskCall<Void> executeTask(TaskRef.Action<I> task, I input) {
        return call(task, input);
    }

    @Override
    public <O> TaskCall<O> executeTask(TaskRef.NoInputFunction<O> task) {
        return call(task, null);
    }

    @Override
    public TaskCall<Void> executeTask(TaskRef.NoInputAction task) {
        return call(task, null);
    }

    @Override
    public <T, I, O> TaskCall<O> executeTask(TaskRef.Method<T, I, O> task, I input) {
        return call(task, input);
    }

    @Override
    public <T, I> TaskCall<Void> executeTask(TaskRef.ActionMethod<T, I> task, I input) {
        return call(task, input);
    }

    @Override
    public <T, O> TaskCall<O> executeTask(TaskRef.NoInputMethod<T, O> task) {
        return call(task, null);
    }

    @Override
    public <T> TaskCall<Void> executeTask(TaskRef.NoInputActionMethod<T> task) {
        return call(task, null);
    }

    private <O> TaskCall<O> call(TaskRef task, Object input) {
        return call(task, input, taskQueue());
    }

    <O> TaskCall<O> call(TaskRef task, Object input, String queue) {
        run.checkUsable();
        return new Task<>(run.runner.registry.task(task), input, queue);
    }

    static io.orcher.internal.proto.kernel.RetryPolicy.Builder encoded(RetryPolicy policy) {
        return io.orcher.internal.proto.kernel.RetryPolicy.newBuilder()
                .setMaxAttempts(Math.max(policy.maxAttempts(), 0)) // 0 is no limit
                .setFirstDelay(Times.of(policy.initialInterval()))
                .setMaxDelay(Times.of(policy.maxInterval()))
                .setDelayMultiplier(policy.backoffCoefficient())
                .addAllNeverRetryTypes(policy.nonRetryableErrorTypes());
    }

    private final class Task<O> implements TaskCall<O> {
        private final TaskDefinition definition;
        private final String what;
        private final RunTask.Builder task;
        private final Run.Call call;

        /** An option was refused: what is left of the call is not what the program meant. */
        private boolean invalid;

        Task(TaskDefinition definition, Object input, String queue) {
            this.definition = definition;
            what = "task \"" + definition.name + "\"";
            task =
                    RunTask.newBuilder()
                            .setTaskType(definition.name)
                            .setTaskQueue(queue)
                            .setAttemptTimeout(Times.of(definition.timeout))
                            .setPriority(definition.priority)
                            .setRetryPolicy(encoded(definition.retryPolicy));
            if (definition.heartbeatTimeout != null) {
                task.setHeartbeatTimeout(Times.of(definition.heartbeatTimeout));
            }
            call =
                    run.issue(
                            StepNames.Kind.TASK,
                            definition.name,
                            satisfied -> {
                                if (invalid) {
                                    return null;
                                }
                                return Command.newBuilder()
                                        .setRunTask(
                                                satisfied
                                                        ? RunTask.newBuilder()
                                                                .setTaskType(definition.name)
                                                        : task);
                            });
            if (!call.isAnswered()) {
                // Now, since the workflow may change the input later.
                invalid = true;
                task.addInput(
                        Codec.payload(run.runner.codec.encode(input, "the input of " + what)));
                invalid = false;
            }
        }

        private TaskCall<O> option(String name, Consumer<RunTask.Builder> change) {
            run.checkUsable();
            if (call.isSealed()) {
                throw new IllegalStateException(
                        what
                                + ": "
                                + name
                                + " was set after the task was sent; chain options onto"
                                + " executeTask");
            }
            invalid = true;
            change.accept(task);
            invalid = false;
            return this;
        }

        private void check(boolean valid, String problem) {
            if (!valid) {
                throw new IllegalArgumentException(what + ": " + problem);
            }
        }

        @Override
        public TaskCall<O> rateLimit(String key, long cost) {
            return option(
                    "rateLimit",
                    task -> {
                        check(!key.isEmpty(), "a rate limit needs a key");
                        check(cost >= 0, "a rate limit's cost is 0 or more, got " + cost);
                        task.setRateLimit(RateLimit.newBuilder().setKey(key).setCost(cost));
                    });
        }

        @Override
        public TaskCall<O> priority(int priority) {
            return option(
                    "priority",
                    task -> {
                        check(priority >= 0, "a priority is 0 or more, got " + priority);
                        task.setPriority(priority);
                    });
        }

        @Override
        public TaskCall<O> timeout(Duration timeout) {
            return option("timeout", task -> task.setAttemptTimeout(encodedTimeout(timeout)));
        }

        private com.google.protobuf.Duration encodedTimeout(Duration timeout) {
            check(
                    !timeout.isNegative() && !timeout.isZero(),
                    "a timeout must be above zero, got " + timeout);
            return Times.of(timeout);
        }

        @Override
        public TaskCall<O> heartbeatTimeout(Duration timeout) {
            return option(
                    "heartbeatTimeout", task -> task.setHeartbeatTimeout(encodedTimeout(timeout)));
        }

        @Override
        public TaskCall<O> queueTimeout(Duration timeout) {
            return option("queueTimeout", task -> task.setQueueTimeout(encodedTimeout(timeout)));
        }

        @Override
        public TaskCall<O> retryPolicy(RetryPolicy policy) {
            return option("retryPolicy", task -> task.setRetryPolicy(encoded(policy)));
        }

        @Override
        public TaskCall<O> header(String name, Object value) {
            return option(
                    "header",
                    task ->
                            task.putHeaders(
                                    name,
                                    Codec.payload(
                                            run.runner.codec.encode(
                                                    value, "header \"" + name + "\" of " + what))));
        }

        @Override
        @SuppressWarnings("unchecked") // the processor took both types from one method
        public O await() {
            Outcome outcome = call.await();
            if (outcome.hasFailure()) {
                Failure failure = outcome.getFailure();
                throw new TaskFailedException(
                        definition.name,
                        outcome.getAttempts(),
                        failure.getMessage(),
                        failure.getErrorType(),
                        Failures.code(failure, outcome.getEnd()));
            }
            return (O)
                    run.runner.codec.decode(
                            outcome.getValue().getData(),
                            definition.output,
                            "the result of " + what);
        }
    }

    // Child workflows.

    @Override
    public <I, O> ChildWorkflowCall<O> executeChildWorkflow(
            WorkflowRef.Function<I, O> workflow, I input) {
        return executeChild(workflow, input);
    }

    @Override
    public <I> ChildWorkflowCall<Void> executeChildWorkflow(
            WorkflowRef.Action<I> workflow, I input) {
        return executeChild(workflow, input);
    }

    @Override
    public <O> ChildWorkflowCall<O> executeChildWorkflow(WorkflowRef.NoInputFunction<O> workflow) {
        return executeChild(workflow, null);
    }

    @Override
    public ChildWorkflowCall<Void> executeChildWorkflow(WorkflowRef.NoInputAction workflow) {
        return executeChild(workflow, null);
    }

    @Override
    public <T, I, O> ChildWorkflowCall<O> executeChildWorkflow(
            WorkflowRef.Method<T, I, O> workflow, I input) {
        return executeChild(workflow, input);
    }

    @Override
    public <T, I> ChildWorkflowCall<Void> executeChildWorkflow(
            WorkflowRef.ActionMethod<T, I> workflow, I input) {
        return executeChild(workflow, input);
    }

    @Override
    public <T, O> ChildWorkflowCall<O> executeChildWorkflow(
            WorkflowRef.NoInputMethod<T, O> workflow) {
        return executeChild(workflow, null);
    }

    @Override
    public <T> ChildWorkflowCall<Void> executeChildWorkflow(
            WorkflowRef.NoInputActionMethod<T> workflow) {
        return executeChild(workflow, null);
    }

    @Override
    public <I, O> ChildWorkflowStart<O> startChildWorkflow(
            WorkflowRef.Function<I, O> workflow, I input) {
        return startChild(workflow, input);
    }

    @Override
    public <I> ChildWorkflowStart<Void> startChildWorkflow(
            WorkflowRef.Action<I> workflow, I input) {
        return startChild(workflow, input);
    }

    @Override
    public <O> ChildWorkflowStart<O> startChildWorkflow(WorkflowRef.NoInputFunction<O> workflow) {
        return startChild(workflow, null);
    }

    @Override
    public ChildWorkflowStart<Void> startChildWorkflow(WorkflowRef.NoInputAction workflow) {
        return startChild(workflow, null);
    }

    @Override
    public <T, I, O> ChildWorkflowStart<O> startChildWorkflow(
            WorkflowRef.Method<T, I, O> workflow, I input) {
        return startChild(workflow, input);
    }

    @Override
    public <T, I> ChildWorkflowStart<Void> startChildWorkflow(
            WorkflowRef.ActionMethod<T, I> workflow, I input) {
        return startChild(workflow, input);
    }

    @Override
    public <T, O> ChildWorkflowStart<O> startChildWorkflow(
            WorkflowRef.NoInputMethod<T, O> workflow) {
        return startChild(workflow, null);
    }

    @Override
    public <T> ChildWorkflowStart<Void> startChildWorkflow(
            WorkflowRef.NoInputActionMethod<T> workflow) {
        return startChild(workflow, null);
    }

    private <O> ChildWorkflowCall<O> executeChild(WorkflowRef workflow, Object input) {
        run.checkUsable();
        return new Children.Called<>(
                new Children.Child<>(run, run.runner.registry.workflow(workflow), input));
    }

    private <O> ChildWorkflowStart<O> startChild(WorkflowRef workflow, Object input) {
        run.checkUsable();
        return new Children.Started<>(
                new Children.Child<>(run, run.runner.registry.workflow(workflow), input));
    }

    // Events.

    @Override
    public <T> T waitForEvent(String eventName, Class<T> type) {
        return value(eventName, type, event(eventName, null));
    }

    @Override
    public <T> T waitForEvent(String eventName, TypeOf<T> type) {
        return value(eventName, type.type(), event(eventName, null));
    }

    @Override
    public void waitForEvent(String eventName) {
        event(eventName, null);
    }

    @Override
    public <T> Optional<T> waitForEventWithTimeout(
            String eventName, Class<T> type, Duration timeout) {
        return Optional.ofNullable(
                value(eventName, type, event(eventName, Children.aboveZero(timeout))));
    }

    @Override
    public <T> Optional<T> waitForEventWithTimeout(
            String eventName, TypeOf<T> type, Duration timeout) {
        return Optional.ofNullable(
                value(eventName, type.type(), event(eventName, Children.aboveZero(timeout))));
    }

    @Override
    public boolean waitForEventWithTimeout(String eventName, Duration timeout) {
        return event(eventName, Children.aboveZero(timeout)) != null;
    }

    private Run.Event event(String name, Duration timeout) {
        run.checkUsable();
        return run.waitForEvent(Children.notEmpty("the event's name", name), timeout);
    }

    @SuppressWarnings("unchecked") // it is read as the type the caller gave
    private <T> T value(String name, Type type, Run.Event event) {
        return event == null
                ? null
                : (T) run.runner.codec.decode(event.value(), type, "the event \"" + name + "\"");
    }

    // Queries and updates.

    @Override
    public <A, R> void registerQueryHandler(
            WorkflowRef.Function<A, R> query, Handler<A, R> handler) {
        answerQuery(query, handler);
    }

    @Override
    public <R> void registerQueryHandler(
            WorkflowRef.NoInputFunction<R> query, Callable<R> handler) {
        answerQuery(query, none -> handler.call());
    }

    @Override
    public <T, A, R> void registerQueryHandler(
            WorkflowRef.Method<T, A, R> query, Handler<A, R> handler) {
        answerQuery(query, handler);
    }

    @Override
    public <T, R> void registerQueryHandler(
            WorkflowRef.NoInputMethod<T, R> query, Callable<R> handler) {
        answerQuery(query, none -> handler.call());
    }

    @Override
    public <A, R> void registerUpdateHandler(
            WorkflowRef.Function<A, R> update, Handler<A, R> handler) {
        answerUpdate(update, handler);
    }

    @Override
    public <R> void registerUpdateHandler(
            WorkflowRef.NoInputFunction<R> update, Callable<R> handler) {
        answerUpdate(update, none -> handler.call());
    }

    @Override
    public <T, A, R> void registerUpdateHandler(
            WorkflowRef.Method<T, A, R> update, Handler<A, R> handler) {
        answerUpdate(update, handler);
    }

    @Override
    public <T, R> void registerUpdateHandler(
            WorkflowRef.NoInputMethod<T, R> update, Callable<R> handler) {
        answerUpdate(update, none -> handler.call());
    }

    private void answerQuery(WorkflowRef query, Handler<?, ?> handler) {
        run.checkUsable();
        HandlerDefinition definition = run.runner.registry.query(query);
        run.queryHandlers.put(definition.name, answering(definition, handler));
    }

    private void answerUpdate(WorkflowRef update, Handler<?, ?> handler) {
        run.checkUsable();
        HandlerDefinition definition = run.runner.registry.update(update);
        run.updateHandlers.put(definition.name, answering(definition, handler));
    }

    @SuppressWarnings("unchecked") // the compiler checked it against the method's types
    private Run.Handler answering(HandlerDefinition definition, Handler<?, ?> handler) {
        var typed = (Handler<Object, Object>) handler;
        return args -> definition.answer(run.runner.codec, args, typed::handle);
    }

    @Override
    public SessionContext createSession(SessionOptions options) {
        run.checkUsable();
        return new Session(this, run, options);
    }

    // Restarts and changes to the code.

    @Override
    public RestartFresh restartFresh(Object input) {
        run.checkUsable();
        try {
            return new Restart(
                    run.runner.codec.encode(
                            input,
                            "the input to restart workflow \"" + workflowType() + "\" with"));
        } catch (OrcherException e) {
            throw ApplicationException.nonRetryable("InvalidInput", e.getMessage(), e);
        }
    }

    @Override
    public boolean patched(String patchId) {
        run.checkUsable();
        return run.isPatched(Children.notEmpty("the patch's id", patchId));
    }

    // Other steps.

    @Override
    public void sleep(Duration duration) {
        run.checkUsable();
        if (duration.isNegative()) {
            throw new IllegalArgumentException("a wait can't be negative, got " + duration);
        }
        run.startTimer("timer", duration).await();
    }

    @Override
    public <T> T execute(String stepName, Class<T> type, Callable<T> step) {
        return record(stepName, type, step);
    }

    @Override
    public <T> T execute(String stepName, TypeOf<T> type, Callable<T> step) {
        return record(stepName, type.type(), step);
    }

    @Override
    public void execute(String stepName, Action step) {
        record(
                stepName,
                null,
                () -> {
                    step.run();
                    return null;
                });
    }

    @SuppressWarnings("unchecked") // it is written and read as the type the caller gave
    private <T> T record(String stepName, Type type, Callable<T> step) {
        run.checkUsable();
        if (stepName.isEmpty()) {
            throw new IllegalArgumentException("a step needs a name");
        }
        String what = "the value of step \"" + stepName + "\"";
        Codec codec = run.runner.codec;
        Outcome outcome = run.recordValue(stepName, null, () -> codec.encode(step.call(), what));
        if (outcome.hasFailure()) {
            Failure failure = outcome.getFailure();
            throw new StepFailedException(stepName, failure.getMessage(), failure.getErrorType());
        }
        return (T) codec.decode(outcome.getValue().getData(), type, what);
    }

    @Override
    public <T> Future<T> async(Callable<T> branch) {
        run.checkUsable();
        var result = new Branch<T>();
        run.start(
                "/" + ++branches,
                () -> {
                    try {
                        result.value = branch.call();
                    } catch (Throwable e) {
                        result.failure = e;
                    }
                    result.done = true;
                });
        return result;
    }

    @Override
    public Future<Void> async(Action branch) {
        return async(
                () -> {
                    branch.run();
                    return null;
                });
    }

    private final class Branch<T> implements Future<T> {
        private T value;
        private Throwable failure;
        private boolean done;

        @Override
        public T await() {
            run.checkUsable();
            if (!done) {
                run.park(() -> done);
            }
            if (failure instanceof RuntimeException e) {
                throw e;
            }
            if (failure instanceof Error e) {
                throw e;
            }
            if (failure != null) {
                throw new OrcherException(failure.toString(), failure);
            }
            return value;
        }
    }

    // State, time and random values.

    @Override
    public void setState(String key, Object value) {
        run.checkTurn();
        if (run.isInQuery()) {
            throw new IllegalStateException(
                    "a query can't change the workflow's state; an update can");
        }
        run.state.put(key, run.runner.codec.encode(value, "the state \"" + key + "\""));
    }

    @Override
    public <T> Optional<T> getState(String key, Class<T> type) {
        return state(key, type);
    }

    @Override
    public <T> Optional<T> getState(String key, TypeOf<T> type) {
        return state(key, type.type());
    }

    @SuppressWarnings("unchecked") // it is read as the type the caller gave
    private <T> Optional<T> state(String key, Type type) {
        run.checkTurn();
        ByteString data = run.state.get(key);
        return data == null
                ? Optional.empty()
                : Optional.ofNullable(
                        (T) run.runner.codec.decode(data, type, "the state \"" + key + "\""));
    }

    @Override
    public WorkflowTime time() {
        return () -> {
            run.checkTurn();
            return run.now();
        };
    }

    @Override
    public WorkflowRandom random() {
        run.checkTurn();
        // A replay does not run a query, so it must not take values the workflow would have had.
        return run.isInQuery() ? new Random(run.random) : run.random;
    }

    // What the run is.

    @Override
    public String workflowId() {
        return run.ref.getWorkflowId();
    }

    @Override
    public String runId() {
        return run.ref.getRunId();
    }

    @Override
    public String workflowType() {
        return run.ref.getWorkflowType();
    }

    @Override
    public String taskQueue() {
        return run.ref.getTaskQueue();
    }

    @Override
    public String namespace() {
        return run.ref.getNamespace();
    }

    @Override
    public int attempt() {
        return Math.max(run.started.getAttempt(), 1);
    }

    @Override
    public boolean isReplaying() {
        return !run.isNovel();
    }

    @Override
    public boolean isCancelRequested() {
        return run.isCancelDelivered();
    }
}
