package io.orcher.opentelemetry;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.orcher.Interceptor;
import io.orcher.SharedActorContext;
import io.orcher.TaskContext;
import io.orcher.WorkflowContext;
import io.orcher.internal.Ending;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Opens an OpenTelemetry span for each workflow run, each attempt of a task and each operation on
 * an actor.
 *
 * <p>The spans of a run are in one trace, whichever workers did the work, because its id is made
 * from that of the run. For the workflow's span to be the parent of those of its tasks, the tracer
 * provider also needs {@link RunIdGenerator}:
 *
 * <pre>{@code
 * var provider = SdkTracerProvider.builder()
 *         .addSpanProcessor(BatchSpanProcessor.builder(exporter).build())
 *         .setIdGenerator(RunIdGenerator.create())
 *         .build();
 * }</pre>
 *
 * <p>A workflow's span is sent when the run ends, once however often its code is replayed. A task
 * runs with its span as the current one, so that those of its own HTTP or database calls go under
 * it. An operation's trace is its own.
 *
 * <p>A run that is terminated or times out has no span of its own, only those of its tasks, because
 * the engine ends it without the worker.
 *
 * <p>Workflow ids, run ids, actor keys, and a failure with its stack trace are on the spans, also
 * when the worker encrypts its values. Keep personal data, such as email addresses, out of them.
 * Inputs and results are not on the spans.
 */
public final class TracingInterceptor implements Interceptor {
    // Null for the program's own.
    private final OpenTelemetry given;
    private final double sampleRatio;
    // Taken when first used, since the program may set its own only after this is created.
    private volatile Tracer tracer;

    private TracingInterceptor(OpenTelemetry given, double sampleRatio) {
        this.given = given;
        this.sampleRatio = sampleRatio;
    }

    /** Traces every run, with the program's own OpenTelemetry, {@link GlobalOpenTelemetry}. */
    public static TracingInterceptor create() {
        return new TracingInterceptor(null, 1);
    }

    /** Traces with this one instead of the program's own. */
    public TracingInterceptor openTelemetry(OpenTelemetry openTelemetry) {
        return new TracingInterceptor(
                Objects.requireNonNull(openTelemetry, "openTelemetry"), sampleRatio);
    }

    /**
     * Traces only this part of the runs, from 0 to 1. Every worker decides the same for a run, so
     * it is traced completely or not at all.
     *
     * <p>Use it instead of a ratio on the provider. That one would decide only about the workflow's
     * span, and leave those of its tasks.
     */
    public TracingInterceptor sampleRatio(double ratio) {
        if (!(ratio >= 0 && ratio <= 1)) {
            throw new IllegalArgumentException("sampleRatio must be from 0 to 1, not " + ratio);
        }
        return new TracingInterceptor(given, ratio);
    }

    @Override
    public Object workflow(WorkflowContext ctx, Object input, Next<WorkflowContext> next)
            throws Exception {
        Instant started = ctx.time().now();
        Throwable thrown = null;
        try {
            return next.proceed(ctx, input);
        } catch (Throwable e) {
            thrown = e;
            throw e;
        } finally {
            RunIds ids = RunIds.of(ctx.runId());
            if (!ctx.isReplaying() && ids.sampled(sampleRatio)) {
                Span span =
                        first(
                                ids,
                                () ->
                                        tracer().spanBuilder("workflow." + ctx.workflowType())
                                                .setStartTimestamp(started)
                                                .setAttribute(Keys.WORKFLOW_ID, ctx.workflowId())
                                                .setAttribute(Keys.RUN_ID, ctx.runId())
                                                .setAttribute(
                                                        Keys.WORKFLOW_TYPE, ctx.workflowType()));
                finish(span, Ending.ofWorkflow(ctx, thrown), thrown);
                // The engine's clock said when it started.
                Instant now = Instant.now();
                span.end(now.isBefore(started) ? started : now);
            }
        }
    }

    @Override
    public Object task(TaskContext ctx, Object input, Next<TaskContext> next) throws Exception {
        RunIds ids = RunIds.of(ctx.runId());
        if (!ids.sampled(sampleRatio)) {
            return within(parent(ids, false), ctx, input, next);
        }
        Span span =
                tracer().spanBuilder("task." + ctx.taskType())
                        .setParent(parent(ids, true))
                        .setAttribute(Keys.TASK_NAME, ctx.taskType())
                        .setAttribute(Keys.TASK_ID, ctx.taskId())
                        .setAttribute(Keys.TASK_ATTEMPT, (long) ctx.attempt())
                        .setAttribute(Keys.WORKFLOW_ID, ctx.workflowId())
                        .setAttribute(Keys.RUN_ID, ctx.runId())
                        .startSpan();
        return traced(span, ctx, input, next, thrown -> Ending.ofTask(ctx, thrown));
    }

    @Override
    public Object operation(SharedActorContext ctx, Object input, Next<SharedActorContext> next)
            throws Exception {
        RunIds ids = RunIds.of(ctx.executionId());
        if (!ids.sampled(sampleRatio)) {
            return within(parent(ids, false), ctx, input, next);
        }
        String name = "actor." + ctx.actorName() + "." + ctx.operationName();
        // Nothing refers to its ids, so random ones do as well.
        Span span =
                tracer().spanBuilder(name)
                        .setNoParent()
                        .setAttribute(Keys.ACTOR_NAME, ctx.actorName())
                        .setAttribute(Keys.ACTOR_KEY, ctx.key())
                        .setAttribute(Keys.ACTOR_OPERATION, ctx.operationName())
                        .startSpan();
        return traced(span, ctx, input, next, thrown -> Ending.of(thrown));
    }

    private static <C> Object traced(
            Span span, C ctx, Object input, Next<C> next, Function<Throwable, Ending> ending)
            throws Exception {
        Throwable thrown = null;
        try {
            return within(Context.current().with(span), ctx, input, next);
        } catch (Throwable e) {
            thrown = e;
            throw e;
        } finally {
            finish(span, ending.apply(thrown), thrown);
            span.end();
        }
    }

    /** Runs it so that the spans it opens itself are under the one in this context. */
    private static <C> Object within(Context context, C ctx, Object input, Next<C> next)
            throws Exception {
        Scope scope = context.makeCurrent();
        try {
            return next.proceed(ctx, input);
        } finally {
            scope.close();
        }
    }

    /**
     * Starts the span with these ids. Without {@link RunIdGenerator} the provider can't be given
     * its id, and it goes into the trace beside those of the tasks.
     */
    private static Span first(RunIds ids, Supplier<SpanBuilder> builder) {
        if (RunIds.generated) {
            Span span;
            RunIds.NEXT.set(ids);
            try {
                span = builder.get().setNoParent().startSpan();
            } finally {
                RunIds.NEXT.remove();
            }
            // Another provider than the one that has the generator makes its own ids.
            if (span.getSpanContext().getTraceId().equals(ids.trace())) {
                return span;
            }
        }
        return builder.get().setParent(parent(ids, true)).startSpan();
    }

    private static Context parent(RunIds ids, boolean sampled) {
        return Context.root()
                .with(
                        Span.wrap(
                                SpanContext.createFromRemoteParent(
                                        ids.trace(),
                                        ids.span(),
                                        sampled ? TraceFlags.getSampled() : TraceFlags.getDefault(),
                                        TraceState.getDefault())));
    }

    private static void finish(Span span, Ending ending, Throwable thrown) {
        span.setAttribute(Keys.OUTCOME, Keys.outcome(ending));
        if (ending == Ending.COMPLETED) {
            span.setStatus(StatusCode.OK);
        } else if (ending == Ending.FAILED) {
            span.recordException(thrown);
            span.setStatus(StatusCode.ERROR, String.valueOf(thrown.getMessage()));
        }
    }

    private Tracer tracer() {
        Tracer made = tracer;
        if (made == null) {
            OpenTelemetry from = given == null ? GlobalOpenTelemetry.get() : given;
            made = from.getTracer(Keys.SCOPE);
            tracer = made;
        }
        return made;
    }
}
