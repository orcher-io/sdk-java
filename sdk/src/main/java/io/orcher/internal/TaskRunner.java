package io.orcher.internal;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.Interceptor;
import io.orcher.RateLimitedException;
import io.orcher.TaskContext;
import io.orcher.internal.Registry.TaskDefinition;
import io.orcher.internal.proto.host.TaskAssignment;
import io.orcher.internal.proto.host.TaskHeartbeat;
import io.orcher.internal.proto.host.TaskOutcome;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.FailureCode;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Runs tasks. */
public final class TaskRunner {
    private static final System.Logger LOG = System.getLogger("io.orcher.Task");

    /** What a running task asks of the worker's host. */
    public interface Reports extends Streams {
        /**
         * Waits until the engine asks the task to stop, or its outcome is reported.
         *
         * @return whether it is to stop
         */
        boolean awaitTaskCancelled(byte[] token) throws CoreException, InterruptedException;

        /**
         * @return whether the task is to stop
         */
        boolean heartbeat(TaskHeartbeat heartbeat)
                throws CoreException, InvalidProtocolBufferException;
    }

    /** Ends attempts that run out of time. */
    private static final ScheduledThreadPoolExecutor TIMER = timer();

    private static ScheduledThreadPoolExecutor timer() {
        var timer =
                new ScheduledThreadPoolExecutor(
                        1, Thread.ofPlatform().daemon().name("orcher-task-timer").factory());
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    private final Map<String, TaskDefinition> tasks = new HashMap<>();

    /** The object that each task that is an instance method runs on, by the task's name. */
    private final Map<String, Object> instances;

    private final Codec codec;
    private final Within<TaskContext> within;
    private final Reports reports;
    private final Set<Attempt> running = ConcurrentHashMap.newKeySet();
    private volatile boolean stopping;

    TaskRunner(
            Collection<TaskDefinition> tasks,
            Map<String, Object> instances,
            Codec codec,
            List<Interceptor> interceptors,
            Reports reports) {
        tasks.forEach(definition -> this.tasks.put(definition.name, definition));
        this.instances = instances;
        this.codec = codec;
        within = Within.tasks(interceptors);
        this.reports = reports;
    }

    public TaskRunner(
            Collection<TaskDefinition> tasks,
            Map<String, Object> instances,
            Codec codec,
            List<Interceptor> interceptors,
            Host host) {
        this(tasks, instances, codec, interceptors, (Reports) host);
    }

    /** Asks every running task to stop, and those that start later. */
    public void stopAll() {
        stopping = true;
        running.forEach(attempt -> attempt.stop(Attempt.Stop.WORKER));
    }

    /** Runs one attempt of a task on this thread. */
    public TaskOutcome run(TaskAssignment assignment) {
        var outcome = TaskOutcome.newBuilder().setToken(assignment.getToken());
        var attempt = new Attempt(assignment, codec, reports);
        TaskDefinition definition = tasks.get(assignment.getTaskType());
        if (definition == null) {
            String why = "this worker has no task \"" + assignment.getTaskType() + "\"";
            log(attempt, null, why);
            return outcome.setFailure(
                            Failure.newBuilder()
                                    .setMessage(why)
                                    .setCode(FailureCode.FAILURE_CODE_APPLICATION))
                    .build();
        }

        running.add(attempt);
        if (stopping) {
            attempt.stop(Attempt.Stop.WORKER);
        }
        ScheduledFuture<?> limit = null;
        if (assignment.hasAttemptTimeout()) {
            long nanos = Times.of(assignment.getAttemptTimeout()).toNanos();
            if (nanos > 0) {
                limit =
                        TIMER.schedule(
                                () -> attempt.stop(Attempt.Stop.TIMED_OUT),
                                nanos,
                                TimeUnit.NANOSECONDS);
            }
        }
        // It ends once the outcome is reported, if not before.
        Thread.ofVirtual().name("orcher-task-watch").start(() -> watch(attempt));

        Throwable thrown = null;
        try {
            outcome.setValue(
                    Codec.payload(
                            definition.invoke(
                                    codec,
                                    assignment.getInputList(),
                                    attempt,
                                    within,
                                    (ctx, input) ->
                                            definition.code.run(
                                                    instances.get(definition.name), ctx, input))));
        } catch (Throwable e) {
            thrown = e;
        } finally {
            attempt.end();
            running.remove(attempt);
            if (limit != null) {
                limit.cancel(false);
            }
        }

        attempt.addTo(outcome);
        if (thrown == null) {
            return outcome.build();
        }
        Failure.Builder failure = Failures.of(thrown);
        Attempt.Stop stopped = attempt.stopped();
        if (stopped == Attempt.Stop.CANCELLED) {
            failure.setCode(FailureCode.FAILURE_CODE_CANCELLED)
                    .setErrorType("Cancelled")
                    .setNonRetryable(true);
        } else if (stopped == Attempt.Stop.TIMED_OUT) {
            failure.setCode(FailureCode.FAILURE_CODE_TIMED_OUT)
                    .setMessage(
                            "the attempt ran longer than its timeout of "
                                    + Times.of(assignment.getAttemptTimeout())
                                    + ": "
                                    + failure.getMessage());
        }
        var limited = Failures.find(thrown, RateLimitedException.class);
        if (limited != null) {
            outcome.setRateLimitedFor(Times.of(limited.retryAfter()));
        }
        log(attempt, thrown, stopped == Attempt.Stop.TIMED_OUT ? failure.getMessage() : thrown);
        return outcome.setFailure(failure).build();
    }

    private void watch(Attempt attempt) {
        try {
            if (reports.awaitTaskCancelled(attempt.token())) {
                attempt.stop(Attempt.Stop.CANCELLED);
            }
        } catch (CoreException | RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, "can't hear whether a task should stop", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** One line for each failed attempt. The worker can't know whether another one follows. */
    private static void log(Attempt attempt, Throwable thrown, Object why) {
        Attempt.Stop stopped = attempt.stopped();
        boolean asked = stopped == Attempt.Stop.CANCELLED || stopped == Attempt.Stop.WORKER;
        // An Error is a mistake in the program, and hard to find without its stack.
        boolean mistake = thrown instanceof Error;
        boolean quiet = asked || (attempt.isFailureLogged() && !mistake);
        boolean stack = mistake || LOG.isLoggable(System.Logger.Level.DEBUG);
        LOG.log(
                quiet ? System.Logger.Level.DEBUG : System.Logger.Level.WARNING,
                () ->
                        LogLine.of(
                                "task \""
                                        + attempt.taskType()
                                        + "\" failed, attempt "
                                        + attempt.attempt()
                                        + ", task id "
                                        + attempt.taskId()
                                        + ", workflow id "
                                        + attempt.workflowId()
                                        + ", run id "
                                        + attempt.runId()
                                        + ": "
                                        + why),
                stack ? thrown : null);
    }
}
