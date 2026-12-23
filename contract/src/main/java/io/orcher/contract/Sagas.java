package io.orcher.contract;

import static io.orcher.contract.Seen.object;

import io.orcher.Saga;
import io.orcher.SagaCompensationException;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.TaskFailedException;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import java.util.List;
import java.util.Map;

/** Sagas whose compensations fail. */
final class Sagas {
    private static final String REFUSED = "the carrier refused the parcel";

    private Sagas() {}

    @Task(name = "saga_reserve", retry = 1)
    static void reserve(TaskContext ctx) {}

    @Task(name = "saga_charge", retry = 1)
    static void charge(TaskContext ctx) {}

    @Task(name = "saga_ship", retry = 1)
    static void ship(TaskContext ctx) {
        throw new IllegalStateException(REFUSED);
    }

    @Task(name = "saga_release", retry = 1)
    static void release(TaskContext ctx, Seen.Keyed input) {
        Seen.add("saga", input.key(), "saga_release");
    }

    @Task(name = "saga_refund", retry = 1)
    static void refund(TaskContext ctx, Seen.Keyed input) {
        Seen.add("saga", input.key(), "saga_refund");
        throw new IllegalStateException("the refund was declined");
    }

    @Task(name = "saga_compensations_ran", retry = 1)
    static List<Object> compensationsRan(TaskContext ctx, Seen.Keyed input) {
        return Seen.added("saga", input.key());
    }

    /** A saga that has taken the two steps both workflows start with. */
    private static Saga twoSteps(WorkflowContext ctx, Seen.Keyed key) {
        var saga = new Saga();
        saga.addStep(() -> ctx.executeTask(Sagas::reserve).await())
                .withCompensation(() -> ctx.executeTask(Sagas::release, key).await())
                .name("saga_release")
                .execute();
        saga.addStep(() -> ctx.executeTask(Sagas::charge).await())
                .withCompensation(() -> ctx.executeTask(Sagas::refund, key).await())
                .name("saga_refund")
                .execute();
        return saga;
    }

    @Workflow(name = "saga_step_failure")
    static Map<String, Object> sagaStepFailure(WorkflowContext ctx) {
        var key = new Seen.Keyed(ctx.workflowId());
        var saga = twoSteps(ctx, key);
        int failed = 0;
        Exception stepFailure = null;
        try {
            saga.addStep(() -> ctx.executeTask(Sagas::ship).await()).execute();
        } catch (SagaCompensationException e) {
            failed = e.failed().size();
            stepFailure = e.stepFailure();
        } catch (TaskFailedException e) {
            stepFailure = e;
        }
        return object(
                "compensation_failed",
                failed > 0,
                "failed_compensations",
                failed,
                "step_failure_kept",
                stepFailure != null && stepFailure.getMessage().contains(REFUSED),
                "compensations_ran",
                ctx.executeTask(Sagas::compensationsRan, key).await());
    }

    @Workflow(name = "saga_compensate_failure")
    static Map<String, Object> sagaCompensateFailure(WorkflowContext ctx) {
        var key = new Seen.Keyed(ctx.workflowId());
        var saga = twoSteps(ctx, key);
        int failed = 0;
        try {
            saga.compensate();
        } catch (SagaCompensationException e) {
            failed = e.failed().size();
        }
        return object(
                "compensation_failed",
                failed > 0,
                "failed_compensations",
                failed,
                "compensations_ran",
                ctx.executeTask(Sagas::compensationsRan, key).await());
    }
}
