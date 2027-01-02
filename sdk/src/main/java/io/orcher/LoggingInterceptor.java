package io.orcher;

import io.orcher.internal.Attempt;
import io.orcher.internal.Codec;
import io.orcher.internal.Ending;
import io.orcher.internal.LogLine;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Logs when a workflow, an attempt of a task and an operation on an actor start and end, with how
 * long they took and why they failed.
 *
 * <pre>{@code
 * Worker.builder().taskQueue("orders").interceptor(LoggingInterceptor.create()).build();
 * }</pre>
 *
 * <p>A failure is logged as an error and the rest as info, to the loggers {@code
 * io.orcher.Workflow}, {@code io.orcher.Task} and {@code io.orcher.Actor}. A workflow is logged
 * once however often its code is replayed, and its duration is from when the run started, waits
 * included. A run that is terminated or times out has no line for its end, because the engine ends
 * it without the worker.
 *
 * <p>Workflow ids, actor keys and the text of an error are logged also when the worker encrypts its
 * values. A line break in one is written as {@code \n}, so that each entry stays on one line.
 */
public final class LoggingInterceptor implements Interceptor {
    private static final System.Logger WORKFLOWS = System.getLogger("io.orcher.Workflow");
    private static final System.Logger TASKS = System.getLogger("io.orcher.Task");
    private static final System.Logger ACTORS = System.getLogger("io.orcher.Actor");
    private static final int MAX_LENGTH = 500;
    private static final Codec JSON = new Codec(Codec.DEFAULT_MAPPER);

    private final boolean logInput;
    private final boolean logOutput;
    private final int maxInputLength;
    private final int maxOutputLength;

    private LoggingInterceptor(
            boolean logInput, boolean logOutput, int maxInputLength, int maxOutputLength) {
        this.logInput = logInput;
        this.logOutput = logOutput;
        this.maxInputLength = maxInputLength;
        this.maxOutputLength = maxOutputLength;
    }

    /** Logs no inputs and no results. */
    public static LoggingInterceptor create() {
        return new LoggingInterceptor(false, false, MAX_LENGTH, MAX_LENGTH);
    }

    /**
     * Adds the input to the line of a start, as JSON. Inputs can hold personal data and secrets,
     * also those that the worker encrypts for the engine.
     */
    public LoggingInterceptor logInput() {
        return new LoggingInterceptor(true, logOutput, maxInputLength, maxOutputLength);
    }

    /** Adds the result to the line of an end, as JSON. The same care applies. */
    public LoggingInterceptor logOutput() {
        return new LoggingInterceptor(logInput, true, maxInputLength, maxOutputLength);
    }

    /** Cuts an input that is logged to that many bytes. The default is 500. */
    public LoggingInterceptor maxInputLength(int bytes) {
        Checks.atLeast("maxInputLength", bytes, 1);
        return new LoggingInterceptor(logInput, logOutput, bytes, maxOutputLength);
    }

    /** Cuts a result that is logged to that many bytes. The default is 500. */
    public LoggingInterceptor maxOutputLength(int bytes) {
        Checks.atLeast("maxOutputLength", bytes, 1);
        return new LoggingInterceptor(logInput, logOutput, maxInputLength, bytes);
    }

    @Override
    public Object workflow(WorkflowContext ctx, Object input, Next<WorkflowContext> next)
            throws Exception {
        String what = "workflow \"" + ctx.workflowType() + "\"";
        String ids = ", workflow id " + ctx.workflowId() + ", run id " + ctx.runId();
        Instant started = ctx.time().now();
        if (!ctx.isReplaying()) {
            started(WORKFLOWS, what, ids, input);
        }
        Object result = null;
        Throwable thrown = null;
        try {
            result = next.proceed(ctx, input);
            return result;
        } catch (Throwable e) {
            thrown = e;
            throw e;
        } finally {
            if (!ctx.isReplaying()) {
                // The engine's clock said when it started.
                Duration took = Duration.between(started, Instant.now());
                ended(WORKFLOWS, what, ids, took, result, thrown, Ending.ofWorkflow(ctx, thrown));
            }
        }
    }

    @Override
    public Object task(TaskContext ctx, Object input, Next<TaskContext> next) throws Exception {
        String what = "task \"" + ctx.taskType() + "\"";
        String ids =
                ", attempt "
                        + ctx.attempt()
                        + ", task id "
                        + ctx.taskId()
                        + ", workflow id "
                        + ctx.workflowId()
                        + ", run id "
                        + ctx.runId();
        started(TASKS, what, ids, input);
        long started = System.nanoTime();
        Object result = null;
        Throwable thrown = null;
        try {
            result = next.proceed(ctx, input);
            return result;
        } catch (Throwable e) {
            thrown = e;
            throw e;
        } finally {
            Duration took = Duration.ofNanos(System.nanoTime() - started);
            Ending ending = Ending.ofTask(ctx, thrown);
            ended(TASKS, what, ids, took, result, thrown, ending);
            if (ending == Ending.FAILED && ctx instanceof Attempt attempt) {
                attempt.failureLogged();
            }
        }
    }

    @Override
    public Object operation(SharedActorContext ctx, Object input, Next<SharedActorContext> next)
            throws Exception {
        String what = "operation \"" + ctx.operationName() + "\"";
        String ids =
                " on actor \""
                        + ctx.actorName()
                        + "\", key \""
                        + ctx.key()
                        + "\", execution id "
                        + ctx.executionId();
        started(ACTORS, what, ids, input);
        long started = System.nanoTime();
        Object result = null;
        Throwable thrown = null;
        try {
            result = next.proceed(ctx, input);
            return result;
        } catch (Throwable e) {
            thrown = e;
            throw e;
        } finally {
            Duration took = Duration.ofNanos(System.nanoTime() - started);
            ended(ACTORS, what, ids, took, result, thrown, Ending.of(thrown));
        }
    }

    private void started(System.Logger log, String what, String ids, Object input) {
        log.log(
                System.Logger.Level.INFO,
                () ->
                        LogLine.of(
                                what
                                        + " started"
                                        + ids
                                        + (logInput
                                                ? ", input " + text(input, maxInputLength)
                                                : "")));
    }

    private void ended(
            System.Logger log,
            String what,
            String ids,
            Duration took,
            Object result,
            Throwable thrown,
            Ending ending) {
        String end =
                switch (ending) {
                    case COMPLETED -> " completed";
                    case FAILED -> " failed";
                    case CANCELLED -> " cancelled";
                    case RESTARTED_FRESH -> " restarted fresh";
                };
        log.log(
                ending == Ending.FAILED ? System.Logger.Level.ERROR : System.Logger.Level.INFO,
                () -> {
                    // The clocks of the engine and of this machine can differ.
                    double seconds = Math.max(took.toNanos(), 0) / 1e9;
                    String line =
                            what
                                    + end
                                    + " after "
                                    + String.format(Locale.ROOT, "%.3f s", seconds)
                                    + ids;
                    if (ending == Ending.FAILED) {
                        return LogLine.of(line + ": " + thrown);
                    }
                    return LogLine.of(
                            ending == Ending.COMPLETED && logOutput
                                    ? line + ", output " + text(result, maxOutputLength)
                                    : line);
                });
    }

    /** A value as JSON, cut to {@code limit} bytes. */
    private static String text(Object value, int limit) {
        byte[] json;
        try {
            json = JSON.encode(value, "the value").toByteArray();
        } catch (RuntimeException e) {
            return "(not JSON: " + e.getMessage() + ")";
        }
        if (json.length <= limit) {
            return new String(json, StandardCharsets.UTF_8);
        }
        int end = limit;
        // Not in the middle of a character.
        while (end > 0 && (json[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(json, 0, end, StandardCharsets.UTF_8) + "...";
    }
}
