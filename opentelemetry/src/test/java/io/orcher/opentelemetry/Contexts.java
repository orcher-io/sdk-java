package io.orcher.opentelemetry;

import io.orcher.SharedActorContext;
import io.orcher.TaskContext;
import io.orcher.WorkflowContext;
import io.orcher.WorkflowTime;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Map;

/** Contexts that answer only what the interceptors ask. */
final class Contexts {
    private Contexts() {}

    private static <T> T fake(Class<T> type, Map<String, Object> answers) {
        return type.cast(
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            if (!answers.containsKey(method.getName())) {
                                throw new UnsupportedOperationException(method.getName());
                            }
                            return answers.get(method.getName());
                        }));
    }

    static WorkflowContext workflow(Instant now, boolean replaying, boolean cancelled) {
        return fake(
                WorkflowContext.class,
                Map.of(
                        "workflowId",
                        "order-1",
                        "runId",
                        "run-1",
                        "workflowType",
                        "checkout",
                        "time",
                        fake(WorkflowTime.class, Map.of("now", now)),
                        "isReplaying",
                        replaying,
                        "isCancelRequested",
                        cancelled));
    }

    static TaskContext task(int attempt, boolean cancelled) {
        return fake(
                TaskContext.class,
                Map.of(
                        "workflowId",
                        "order-1",
                        "runId",
                        "run-1",
                        "taskId",
                        "task-1",
                        "taskType",
                        "charge",
                        "attempt",
                        attempt,
                        "isCancelled",
                        cancelled));
    }

    static SharedActorContext operation() {
        return fake(
                SharedActorContext.class,
                Map.of(
                        "actorName", "cart",
                        "key", "maria",
                        "operationName", "add",
                        "executionId", "execution-1"));
    }
}
