package io.orcher.contract;

import static io.orcher.contract.Seen.object;

import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Values and events, which arrive as they were sent. */
final class Values {
    record Kind(String kind) {}

    record Item(String name, int count, List<String> tags, boolean gift) {}

    private Values() {}

    @Workflow
    static Map<String, Object> echo(WorkflowContext ctx, Map<String, Object> input) {
        return input;
    }

    @Task(name = "echo_task")
    static Map<String, Object> echoTask(TaskContext ctx, Object value) {
        return object("echoed", value);
    }

    @Workflow(name = "task_input_roundtrip")
    static Map<String, Object> taskInputRoundtrip(WorkflowContext ctx, Map<String, Object> input) {
        return ctx.executeTask(Values::echoTask, input.get("value")).await();
    }

    private static Object falsy(String kind) {
        return switch (kind) {
            case "zero" -> 0;
            case "false" -> false;
            case "empty_string" -> "";
            case "null" -> null;
            case "empty_list" -> List.of();
            case "empty_object" -> Map.of();
            default -> throw new IllegalArgumentException("no falsy value is named " + kind);
        };
    }

    @Task(name = "falsy_value")
    static Object falsyValue(TaskContext ctx, Kind input) {
        return falsy(input.kind());
    }

    @Workflow(name = "falsy_task_results")
    static Map<String, Object> falsyTaskResults(WorkflowContext ctx) {
        var values = new ArrayList<>();
        for (String kind :
                List.of("zero", "false", "empty_string", "null", "empty_list", "empty_object")) {
            values.add(ctx.executeTask(Values::falsyValue, new Kind(kind)).await());
        }
        return object("values", values);
    }

    @Workflow(name = "falsy_result")
    static Object falsyResult(WorkflowContext ctx, Kind input) {
        return falsy(input.kind());
    }

    @Task(name = "list_task")
    static List<Object> listTask(TaskContext ctx, List<Object> items) {
        return items;
    }

    @Workflow(name = "list_input")
    static Map<String, Object> listInput(WorkflowContext ctx, List<Object> items) {
        var received = ctx.executeTask(Values::listTask, items).await();
        return object("workflow_received", items, "task_received", received);
    }

    @Task(name = "several_arguments_task")
    static Item severalArgumentsTask(TaskContext ctx, Item input) {
        return input;
    }

    @Workflow(name = "several_arguments")
    static Map<String, Object> severalArguments(WorkflowContext ctx, Item input) {
        var received = ctx.executeTask(Values::severalArgumentsTask, input).await();
        return object("workflow_received", input, "task_received", received);
    }

    @Workflow(name = "wait_for_event_echo")
    static Map<String, Object> waitForEventEcho(WorkflowContext ctx, Seen.Keyed input) {
        int activations = Seen.count("activation", input.key());
        Object received = ctx.waitForEvent("contract_event", Object.class);
        return object("received", received, "activations", activations);
    }

    @Workflow(name = "wait_for_event_timeout")
    static Map<String, Object> waitForEventTimeout(WorkflowContext ctx, Seen.Keyed input) {
        var received =
                ctx.waitForEventWithTimeout("contract_event", Object.class, Duration.ofSeconds(2));
        return object("received", received.orElse(null), "timed_out", received.isEmpty());
    }
}
