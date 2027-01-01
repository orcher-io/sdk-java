package io.orcher.internal;

import io.orcher.RestartFresh;
import io.orcher.TaskContext;
import io.orcher.WorkflowCanceledException;
import io.orcher.WorkflowContext;

/** How what an interceptor wraps ended, for those that come with the SDK. */
public enum Ending {
    COMPLETED,
    FAILED,
    CANCELLED,
    RESTARTED_FRESH;

    /**
     * How a run ended, as the worker reports it to the engine.
     *
     * @param thrown what the code threw, or null
     */
    public static Ending ofWorkflow(WorkflowContext ctx, Throwable thrown) {
        if (Failures.find(thrown, RestartFresh.class) != null) {
            return RESTARTED_FRESH;
        }
        if (ctx.isCancelRequested()
                && Failures.find(thrown, WorkflowCanceledException.class) != null) {
            return CANCELLED;
        }
        return of(thrown);
    }

    /** How an attempt of a task ended. */
    public static Ending ofTask(TaskContext ctx, Throwable thrown) {
        return thrown != null && ctx.isCancelled() ? CANCELLED : of(thrown);
    }

    /** How something that can't be cancelled ended. */
    public static Ending of(Throwable thrown) {
        return thrown == null ? COMPLETED : FAILED;
    }
}
