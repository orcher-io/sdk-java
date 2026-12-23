package io.orcher.contract;

import static io.orcher.contract.Seen.object;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import java.util.Map;

/**
 * Code that changes under a run. The first two workflows are deliberately not deterministic: the
 * run is to be held where it is, and nothing is to run twice.
 */
final class Replays {
    record Long(String key, int steps, @JsonProperty("step_ms") int stepMs) {}

    private Replays() {}

    @Workflow(name = "counted_child")
    static Map<String, Object> countedChild(WorkflowContext ctx, Seen.Keyed input) {
        Seen.count("child run", input.key());
        return object("ran", true);
    }

    @Workflow(name = "child_id_changes_on_replay")
    static Map<String, Object> childIdChangesOnReplay(WorkflowContext ctx, Seen.Keyed input) {
        int n = Seen.count("activation", input.key());
        var child =
                ctx.executeChildWorkflow(Replays::countedChild, input)
                        .workflowId(input.key() + "-child-" + n)
                        .await();
        return object("child", child);
    }

    @Task(name = "replay_first", retry = 1)
    static void first(TaskContext ctx, Seen.Keyed input) {}

    @Task(name = "replay_added", retry = 1)
    static void added(TaskContext ctx, Seen.Keyed input) {}

    @Task(name = "replay_counted", retry = 1)
    static void counted(TaskContext ctx, Seen.Keyed input) {
        Seen.count("replay_counted", input.key());
    }

    @Workflow(name = "task_added_on_replay")
    static void taskAddedOnReplay(WorkflowContext ctx, Seen.Keyed input) {
        Seen.count("activation", input.key());
        boolean changed = Seen.counted("replay_counted", input.key()) > 0;
        ctx.executeTask(Replays::first, input).await();
        if (changed) {
            ctx.executeTask(Replays::added, input).await();
        }
        ctx.executeTask(Replays::counted, input).await();
    }

    @Workflow(name = "long_activation")
    static Map<String, Object> longActivation(WorkflowContext ctx, Long input) {
        Seen.count("activation", input.key());
        for (int i = 0; i < input.steps(); i++) {
            int step = i;
            ctx.execute(
                    "long_step",
                    () -> {
                        Thread.sleep(input.stepMs());
                        Seen.add("steps", input.key(), step);
                    });
        }
        return object("steps", input.steps());
    }
}
