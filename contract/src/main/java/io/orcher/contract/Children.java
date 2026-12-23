package io.orcher.contract;

import static io.orcher.contract.Seen.object;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.orcher.ApplicationException;
import io.orcher.ChildWorkflowFailedException;
import io.orcher.RetryPolicy;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import java.time.Duration;
import java.util.Map;

/** Child workflows, restarts, timers and attempts. */
final class Children {
    private static final RetryPolicy TWO_ATTEMPTS =
            RetryPolicy.maxAttempts(2).initialInterval(Duration.ofSeconds(1));

    record Number(int n) {}

    record Child(@JsonProperty("child_saw") int saw, int doubled) {}

    record Attempt(int attempt) {}

    record Restarts(int count) {}

    private Children() {}

    @Workflow(name = "contract_child")
    static Child contractChild(WorkflowContext ctx, int n) {
        return new Child(n, 2 * n);
    }

    @Workflow(name = "parent_starts_child")
    static Child parentStartsChild(WorkflowContext ctx, Number input) {
        return ctx.executeChildWorkflow(Children::contractChild, input.n()).await();
    }

    @Workflow(name = "failing_child")
    static void failingChild(WorkflowContext ctx) {
        throw new IllegalStateException("intentional child failure");
    }

    @Workflow(name = "parent_catches_child_failure")
    static Map<String, Object> parentCatchesChildFailure(WorkflowContext ctx) {
        try {
            ctx.executeChildWorkflow(Children::failingChild).await();
            return object("child_failed", false);
        } catch (ChildWorkflowFailedException e) {
            return object("child_failed", true);
        }
    }

    @Workflow(name = "fails_first_run")
    static Attempt failsFirstRun(WorkflowContext ctx) {
        if (ctx.attempt() == 1) {
            throw new IllegalStateException("intentional failure of the first run");
        }
        return new Attempt(ctx.attempt());
    }

    @Workflow(name = "non_retryable_first_run")
    static Attempt nonRetryableFirstRun(WorkflowContext ctx) {
        if (ctx.attempt() == 1) {
            throw ApplicationException.nonRetryable("OutOfStock", "out of stock, for good");
        }
        return new Attempt(ctx.attempt());
    }

    @Workflow(name = "parent_retries_child")
    static Map<String, Object> parentRetriesChild(WorkflowContext ctx) {
        var child =
                ctx.executeChildWorkflow(Children::failsFirstRun).retryPolicy(TWO_ATTEMPTS).await();
        return object("child_succeeded", true, "child_attempt", child.attempt());
    }

    @Workflow(name = "parent_non_retryable_child")
    static Map<String, Object> parentNonRetryableChild(WorkflowContext ctx) {
        boolean failed = false;
        try {
            ctx.executeChildWorkflow(Children::nonRetryableFirstRun)
                    .retryPolicy(TWO_ATTEMPTS)
                    .await();
        } catch (ChildWorkflowFailedException e) {
            failed = true;
        }
        var plain =
                ctx.executeChildWorkflow(Children::failsFirstRun).retryPolicy(TWO_ATTEMPTS).await();
        return object("non_retryable_child_failed", failed, "plain_child_attempt", plain.attempt());
    }

    @Workflow(name = "parent_two_children_parallel")
    static Map<String, Object> parentTwoChildren(WorkflowContext ctx) {
        var first = ctx.executeChildWorkflow(Children::contractChild, 10);
        var second = ctx.executeChildWorkflow(Children::contractChild, 20);
        return object("first", first.await().doubled(), "second", second.await().doubled());
    }

    @Workflow(name = "restart_once")
    static Map<String, Object> restartOnce(WorkflowContext ctx, Restarts input) {
        if (input.count() == 0) {
            throw ctx.restartFresh(new Restarts(1));
        }
        return object("restarted", true, "count", input.count());
    }

    @Workflow(name = "sleep_once")
    static Map<String, Object> sleepOnce(WorkflowContext ctx) {
        ctx.sleep(Duration.ofSeconds(1));
        return object("slept", true);
    }

    @Workflow(name = "report_attempt")
    static Attempt reportAttempt(WorkflowContext ctx) {
        return new Attempt(ctx.attempt());
    }
}
