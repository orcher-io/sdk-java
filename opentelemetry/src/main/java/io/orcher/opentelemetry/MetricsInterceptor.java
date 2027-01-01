package io.orcher.opentelemetry;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import io.orcher.Interceptor;
import io.orcher.SharedActorContext;
import io.orcher.TaskContext;
import io.orcher.WorkflowContext;
import io.orcher.internal.Ending;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Counts and times what a worker runs, with OpenTelemetry:
 *
 * <pre>
 * orcher.worker.workflow.started, .completed, .failed         by workflow type
 * orcher.worker.workflow.duration                             and outcome
 * orcher.worker.task.started, .completed, .failed, .retry     by task name
 * orcher.worker.task.duration                                 and outcome
 * orcher.worker.actor.operation.started, .completed, .failed  by actor and operation
 * orcher.worker.actor.operation.duration                      and outcome
 * </pre>
 *
 * <p>Durations are in seconds. A workflow is counted and timed once per run, waits included,
 * however often its code is replayed. A task counts per attempt, and {@code retry} counts those
 * after the first.
 *
 * <p>The outcome is completed, failed, cancelled or restarted_fresh. The last two are counted as
 * neither completed nor failed. A run that is terminated or times out has none, because the engine
 * ends it without the worker: it is only counted as started.
 */
public final class MetricsInterceptor implements Interceptor {
    private static final List<Double> LONG =
            List.of(
                    0.1,
                    0.5,
                    1.0,
                    5.0,
                    10.0,
                    30.0,
                    60.0,
                    300.0,
                    900.0,
                    3600.0,
                    4 * 3600.0,
                    24 * 3600.0,
                    7 * 24 * 3600.0,
                    30 * 24 * 3600.0);
    private static final List<Double> SHORT =
            List.of(
                    0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 30.0, 60.0,
                    300.0, 1800.0, 3600.0);

    // Null for the program's own.
    private final OpenTelemetry given;
    // Made when first used, since the program may set its own only after this is created.
    private volatile Instruments instruments;

    private MetricsInterceptor(OpenTelemetry given) {
        this.given = given;
    }

    /** Measures with the program's own OpenTelemetry, {@link GlobalOpenTelemetry}. */
    public static MetricsInterceptor create() {
        return new MetricsInterceptor(null);
    }

    /** Measures with this one instead of the program's own. */
    public MetricsInterceptor openTelemetry(OpenTelemetry openTelemetry) {
        return new MetricsInterceptor(Objects.requireNonNull(openTelemetry, "openTelemetry"));
    }

    @Override
    public Object workflow(WorkflowContext ctx, Object input, Next<WorkflowContext> next)
            throws Exception {
        Kind workflows = instruments().workflows;
        var which = Attributes.of(Keys.WORKFLOW_TYPE, ctx.workflowType());
        Instant started = ctx.time().now();
        if (!ctx.isReplaying()) {
            workflows.started.add(1, which);
        }
        Throwable thrown = null;
        try {
            return next.proceed(ctx, input);
        } catch (Throwable e) {
            thrown = e;
            throw e;
        } finally {
            if (!ctx.isReplaying()) {
                // The engine's clock said when it started.
                Duration took = Duration.between(started, Instant.now());
                workflows.ended(which, took.toNanos(), Ending.ofWorkflow(ctx, thrown));
            }
        }
    }

    @Override
    public Object task(TaskContext ctx, Object input, Next<TaskContext> next) throws Exception {
        Kind tasks = instruments().tasks;
        var which = Attributes.of(Keys.TASK_NAME, ctx.taskType());
        tasks.started.add(1, which);
        if (ctx.attempt() > 1) {
            instruments().retries.add(1, which);
        }
        long started = System.nanoTime();
        Throwable thrown = null;
        try {
            return next.proceed(ctx, input);
        } catch (Throwable e) {
            thrown = e;
            throw e;
        } finally {
            tasks.ended(which, System.nanoTime() - started, Ending.ofTask(ctx, thrown));
        }
    }

    @Override
    public Object operation(SharedActorContext ctx, Object input, Next<SharedActorContext> next)
            throws Exception {
        Kind operations = instruments().operations;
        var which =
                Attributes.of(
                        Keys.ACTOR_NAME,
                        ctx.actorName(),
                        Keys.ACTOR_OPERATION,
                        ctx.operationName());
        operations.started.add(1, which);
        long started = System.nanoTime();
        Throwable thrown = null;
        try {
            return next.proceed(ctx, input);
        } catch (Throwable e) {
            thrown = e;
            throw e;
        } finally {
            operations.ended(which, System.nanoTime() - started, Ending.of(thrown));
        }
    }

    private Instruments instruments() {
        Instruments made = instruments;
        if (made == null) {
            OpenTelemetry from = given == null ? GlobalOpenTelemetry.get() : given;
            // Made twice, they are the same.
            made = new Instruments(from.getMeter(Keys.SCOPE));
            instruments = made;
        }
        return made;
    }

    private static final class Instruments {
        final Kind workflows;
        final Kind tasks;
        final Kind operations;
        final LongCounter retries;

        Instruments(Meter meter) {
            workflows = new Kind(meter, "workflow", "workflow runs", LONG);
            tasks = new Kind(meter, "task", "task attempts", SHORT);
            operations = new Kind(meter, "actor.operation", "actor operations", SHORT);
            retries = counter(meter, "task.retry", "Task attempts after the first");
        }
    }

    /** What measures one kind of execution. */
    private static final class Kind {
        final LongCounter started;
        final LongCounter completed;
        final LongCounter failed;
        final DoubleHistogram duration;

        Kind(Meter meter, String name, String what, List<Double> bounds) {
            started = counter(meter, name + ".started", "Started " + what);
            completed = counter(meter, name + ".completed", "Completed " + what);
            failed = counter(meter, name + ".failed", "Failed " + what);
            duration =
                    meter.histogramBuilder(PREFIX + name + ".duration")
                            .setUnit("s")
                            .setDescription("How long " + what + " took")
                            .setExplicitBucketBoundariesAdvice(bounds)
                            .build();
        }

        void ended(Attributes which, long nanos, Ending ending) {
            if (ending == Ending.COMPLETED) {
                completed.add(1, which);
            } else if (ending == Ending.FAILED) {
                failed.add(1, which);
            }
            // The clocks of the engine and of this machine can differ.
            duration.record(
                    Math.max(nanos, 0) / 1e9,
                    which.toBuilder().put(Keys.OUTCOME, Keys.outcome(ending)).build());
        }
    }

    // Sets what a worker measures apart from the engine's own metrics.
    private static final String PREFIX = "orcher.worker.";

    private static LongCounter counter(Meter meter, String name, String description) {
        return meter.counterBuilder(PREFIX + name).setDescription(description).build();
    }
}
