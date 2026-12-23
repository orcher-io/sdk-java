package io.orcher.contract;

import static io.orcher.contract.Seen.object;

import io.orcher.Saga;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.Workflow;
import io.orcher.WorkflowCanceledException;
import io.orcher.WorkflowContext;
import java.time.Duration;
import java.util.Map;

/** Workflows that are cancelled. */
final class Cancellation {
    private static final Duration LONG = Duration.ofMinutes(10);

    private Cancellation() {}

    /**
     * Takes long enough to heartbeat. Work that starts after the request is cleanup, which the
     * engine lets finish.
     */
    @Task(name = "cancel_cleanup", retry = 1)
    static String cleanup(TaskContext ctx) {
        try {
            Thread.sleep(2500);
            return "cleaned";
        } catch (InterruptedException e) {
            return "interrupted";
        }
    }

    @Task(name = "cancel_reserve", retry = 1)
    static String reserve(TaskContext ctx) {
        return "reserved";
    }

    @Task(name = "cancel_release", retry = 1)
    static String release(TaskContext ctx) {
        return "released";
    }

    /** Returns once the workflow is told of a cancellation. */
    private static void sleepUntilCancelled(WorkflowContext ctx) {
        try {
            ctx.sleep(LONG);
        } catch (WorkflowCanceledException e) {
            return;
        }
        throw new IllegalStateException("the sleep finished; the cancellation never arrived");
    }

    @Workflow(name = "cancel_sleep")
    static String cancelSleep(WorkflowContext ctx, Seen.Keyed input) {
        ctx.sleep(LONG);
        return "slept";
    }

    @Workflow(name = "cancel_cleanup")
    static Map<String, Object> cancelCleanup(WorkflowContext ctx, Seen.Keyed input) {
        sleepUntilCancelled(ctx);
        String cleanup = ctx.executeTask(Cancellation::cleanup).await();
        return object("told", ctx.isCancelRequested(), "cleanup", cleanup);
    }

    @Workflow(name = "cancel_saga")
    static Map<String, Object> cancelSaga(WorkflowContext ctx, Seen.Keyed input) {
        var saga = new Saga();
        saga.addStep(() -> ctx.executeTask(Cancellation::reserve).await())
                .withCompensation(() -> ctx.executeTask(Cancellation::release).await())
                .execute();
        sleepUntilCancelled(ctx);
        return object("compensated", saga.compensate());
    }

    /** The workflow that is cancelled while its task waits for a worker. */
    static final class Queued {
        static final String PARKED = "parked";

        private Queued() {}

        @Workflow(name = "cancel_queued_task")
        static Map<String, Object> cancelQueuedTask(WorkflowContext ctx, Seen.Keyed input) {
            var call = ctx.executeTask(QueuedTasks::queued, input);
            Seen.count(PARKED, input.key());
            String wait = "completed";
            RuntimeException ended = null;
            try {
                call.await();
            } catch (WorkflowCanceledException e) {
                wait = "cancellation";
                ended = e;
            } catch (RuntimeException e) {
                wait = "task_failed: " + e;
            }
            Seen.add("wait", input.key(), wait);
            ctx.executeTask(QueuedTasks::queuedCleanup, input).await();
            if (ended != null) {
                throw ended;
            }
            return object("queued_task_wait", wait); // which the harness reports
        }
    }

    /** Its tasks, which a second worker runs. */
    static final class QueuedTasks {
        private QueuedTasks() {}

        @Task(name = "cancel_queued", retry = 3)
        static String queued(TaskContext ctx, Seen.Keyed input) {
            Seen.count("queued task", input.key());
            return "ran";
        }

        @Task(name = "cancel_queued_cleanup", retry = 1)
        static String queuedCleanup(TaskContext ctx, Seen.Keyed input) {
            Seen.count("cleanup", input.key());
            return "cleaned";
        }
    }
}
