package io.orcher.contract;

import static io.orcher.contract.Seen.object;

import io.orcher.ApplicationException;
import io.orcher.FailureCode;
import io.orcher.Retry;
import io.orcher.Task;
import io.orcher.TaskCall;
import io.orcher.TaskContext;
import io.orcher.TaskFailedException;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import java.util.Locale;
import java.util.Map;

/** Tasks that fail, and workflows that return how they did. */
final class Failures {
    /** Has the tasks below take their worker's process down. */
    static final String DOOMED = "ORCHER_CONTRACT_DOOMED_WORKER";

    static final int DOOMED_EXIT = 3;

    private Failures() {}

    @Task(name = "always_fail", retry = 1)
    static void alwaysFail(TaskContext ctx) {
        throw new IllegalStateException("intentional contract failure");
    }

    @Task(name = "always_fail_retried", retry = 3)
    static void alwaysFailRetried(TaskContext ctx) {
        throw new IllegalStateException("intentional contract failure (retried)");
    }

    @Task(name = "decline_card", retryPolicy = @Retry(nonRetryableErrorTypes = "CardDeclined"))
    static void declineCard(TaskContext ctx) {
        throw new ApplicationException("CardDeclined", "card declined");
    }

    @Task(name = "throttle", retryPolicy = @Retry(nonRetryableErrorTypes = "CardDeclined"))
    static void throttle(TaskContext ctx) {
        throw new ApplicationException("Throttled", "slow down");
    }

    @Task(name = "close_account", retry = 3)
    static void closeAccount(TaskContext ctx) {
        throw ApplicationException.nonRetryable("AccountClosed", "account closed");
    }

    private static Map<String, Object> caught(TaskCall<?> call) {
        try {
            call.await();
            return object("caught", false);
        } catch (TaskFailedException e) {
            return object(
                    "caught",
                    true,
                    "task_type",
                    e.taskType(),
                    "attempts",
                    e.attempts(),
                    "error_type",
                    e.errorType(),
                    "cancelled",
                    e.code() == FailureCode.CANCELLED);
        }
    }

    @Workflow(name = "catch_task_failure")
    static Map<String, Object> catchTaskFailure(WorkflowContext ctx) {
        return caught(ctx.executeTask(Failures::alwaysFail));
    }

    @Workflow(name = "task_retries_exhausted")
    static Map<String, Object> taskRetriesExhausted(WorkflowContext ctx) {
        return caught(ctx.executeTask(Failures::alwaysFailRetried));
    }

    @Workflow(name = "task_non_retryable_listed")
    static Map<String, Object> taskNonRetryableListed(WorkflowContext ctx) {
        return caught(ctx.executeTask(Failures::declineCard));
    }

    @Workflow(name = "task_non_retryable_marked")
    static Map<String, Object> taskNonRetryableMarked(WorkflowContext ctx) {
        return caught(ctx.executeTask(Failures::closeAccount));
    }

    @Workflow(name = "task_unlisted_retried")
    static Map<String, Object> taskUnlistedRetried(WorkflowContext ctx) {
        return caught(ctx.executeTask(Failures::throttle));
    }

    @Workflow(name = "task_failure_type")
    static Map<String, Object> taskFailureType(WorkflowContext ctx) {
        return caught(ctx.executeTask(Failures::declineCard));
    }

    @Workflow(name = "typed_failure")
    static void typedFailure(WorkflowContext ctx) {
        throw new ApplicationException("ContractFailure", "deliberate contract failure");
    }

    private static Map<String, Object> exitIfDoomed(TaskContext ctx) {
        String doomed = System.getenv(DOOMED);
        if (doomed != null && !doomed.isEmpty()) {
            System.err.println("contract: " + ctx.taskType() + " is taking its worker down");
            Runtime.getRuntime().halt(DOOMED_EXIT); // without a chance to stop in order
        }
        return object("survived_worker_death", true);
    }

    @Task(name = "exit_if_worker_doomed", retry = 3)
    static Map<String, Object> exitIfWorkerDoomed(TaskContext ctx) {
        return exitIfDoomed(ctx);
    }

    @Task(name = "exit_if_worker_doomed_once", retry = 1)
    static Map<String, Object> exitIfWorkerDoomedOnce(TaskContext ctx) {
        return exitIfDoomed(ctx);
    }

    @Workflow(name = "crash_mid_task")
    static Map<String, Object> crashMidTask(WorkflowContext ctx) {
        return ctx.executeTask(Failures::exitIfWorkerDoomed).await();
    }

    @Workflow(name = "task_timeout_terminal")
    static Map<String, Object> taskTimeoutTerminal(WorkflowContext ctx) {
        try {
            ctx.executeTask(Failures::exitIfWorkerDoomedOnce).await();
            return object("caught", false);
        } catch (TaskFailedException e) {
            boolean timedOut = e.getMessage().toLowerCase(Locale.ROOT).contains("timed out");
            return object("caught", true, "task_type", e.taskType(), "timed_out", timedOut);
        }
    }
}
