package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.SessionContext;
import io.orcher.SessionOptions;
import io.orcher.TaskCall;
import io.orcher.TaskFailedException;
import io.orcher.TaskRef;
import io.orcher.internal.proto.kernel.Command;
import io.orcher.internal.proto.kernel.Outcome;
import io.orcher.internal.proto.kernel.RunTask;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongFunction;

/** A session, held by tasks that every worker runs itself, without the SDK. */
final class Session implements SessionContext {
    private static final String CREATE = "__orcher_create_session";
    private static final String COMPLETE = "__orcher_complete_session";
    private static final Duration COMPLETE_TIMEOUT = Duration.ofSeconds(30);

    /** Those tasks have their own fields, whatever the program's mapper does. */
    private static final Codec CODEC = new Codec(Codec.DEFAULT_MAPPER);

    private final RunContext context;
    private final Run run;
    private final String id;
    private final String queue;
    private final String worker;
    private boolean closed;

    Session(RunContext context, Run run, SessionOptions options) {
        this.context = context;
        this.run = run;
        Outcome created =
                call(
                                run,
                                CREATE,
                                run.ref.getTaskQueue(),
                                options.creationTimeout(),
                                sequence -> {
                                    var input = new LinkedHashMap<String, Object>();
                                    // A worker tells its sessions apart by this, whichever run they
                                    // are of.
                                    input.put(
                                            "session_id",
                                            run.ref.getRunId() + "_session_" + sequence);
                                    input.put(
                                            "creation_timeout_ms",
                                            options.creationTimeout().toMillis());
                                    input.put(
                                            "execution_timeout_ms",
                                            options.executionTimeout().toMillis());
                                    input.put("max_concurrent_tasks", options.maxConcurrentTasks());
                                    input.put(
                                            "heartbeat_interval_ms",
                                            options.heartbeatInterval().toMillis());
                                    return input;
                                })
                        .await();
        if (created.hasFailure()) {
            throw new TaskFailedException(
                    CREATE,
                    created.getAttempts(),
                    created.getFailure().getMessage(),
                    created.getFailure().getErrorType(),
                    Failures.code(created.getFailure(), created.getEnd()));
        }
        var info = (Map<?, ?>) CODEC.decode(created.getValue().getData(), Map.class, "a session");
        id = String.valueOf(info.get("session_id"));
        queue = String.valueOf(info.get("session_queue"));
        worker = String.valueOf(info.get("worker_identity"));
    }

    private static Run.Call call(
            Run run, String name, String queue, Duration timeout, LongFunction<Object> input) {
        var made = new Run.Call[1];
        made[0] =
                run.issue(
                        StepNames.Kind.TASK,
                        name,
                        satisfied -> {
                            var task = RunTask.newBuilder().setTaskType(name);
                            if (!satisfied) {
                                ByteString data =
                                        CODEC.encode(input.apply(made[0].sequence), "a session");
                                task.setTaskQueue(queue)
                                        .addInput(Codec.payload(data))
                                        .setAttemptTimeout(Times.of(timeout));
                            }
                            return Command.newBuilder().setRunTask(task);
                        });
        return made[0];
    }

    private <O> TaskCall<O> on(TaskRef task, Object input) {
        run.checkUsable();
        if (closed) {
            throw new IllegalStateException("a task was called on a session that is complete");
        }
        return context.call(task, input, queue);
    }

    @Override
    public <I, O> TaskCall<O> executeTask(TaskRef.Function<I, O> task, I input) {
        return on(task, input);
    }

    @Override
    public <I> TaskCall<Void> executeTask(TaskRef.Action<I> task, I input) {
        return on(task, input);
    }

    @Override
    public <O> TaskCall<O> executeTask(TaskRef.NoInputFunction<O> task) {
        return on(task, null);
    }

    @Override
    public TaskCall<Void> executeTask(TaskRef.NoInputAction task) {
        return on(task, null);
    }

    @Override
    public <T, I, O> TaskCall<O> executeTask(TaskRef.Method<T, I, O> task, I input) {
        return on(task, input);
    }

    @Override
    public <T, I> TaskCall<Void> executeTask(TaskRef.ActionMethod<T, I> task, I input) {
        return on(task, input);
    }

    @Override
    public <T, O> TaskCall<O> executeTask(TaskRef.NoInputMethod<T, O> task) {
        return on(task, null);
    }

    @Override
    public <T> TaskCall<Void> executeTask(TaskRef.NoInputActionMethod<T> task) {
        return on(task, null);
    }

    @Override
    public void complete() {
        if (closed) {
            return;
        }
        run.checkUsable();
        closed = true;
        call(run, COMPLETE, queue, COMPLETE_TIMEOUT, sequence -> Map.of("session_id", id)).keep();
    }

    @Override
    public boolean isOpen() {
        return !closed;
    }

    @Override
    public String sessionId() {
        return id;
    }

    @Override
    public String workerIdentity() {
        return worker;
    }

    @Override
    public String sessionQueue() {
        return queue;
    }
}
