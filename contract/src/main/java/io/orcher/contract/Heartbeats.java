package io.orcher.contract;

import static io.orcher.contract.Seen.object;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import java.time.Duration;
import java.util.Map;

/** Heartbeat timeouts, and tasks that outlive them. */
final class Heartbeats {
    record Sleep(@JsonProperty("sleep_secs") int seconds) {}

    record Beats(int beats, @JsonProperty("interval_ms") int intervalMs) {}

    private Heartbeats() {}

    /** Null when there is no limit. */
    private static Long seconds(Duration limit) {
        return limit.isZero() ? null : Math.round(limit.toMillis() / 1000.0);
    }

    @Task(name = "timeouts_echo_task")
    static Map<String, Object> timeoutsEchoTask(TaskContext ctx) {
        return object("heartbeat_secs", seconds(ctx.heartbeatTimeout()));
    }

    @Workflow(name = "task_timeouts_echo")
    static Map<String, Object> taskTimeoutsEcho(WorkflowContext ctx) {
        return ctx.executeTask(Heartbeats::timeoutsEchoTask)
                .heartbeatTimeout(Duration.ofSeconds(15))
                .await();
    }

    @Task(name = "sleep_past_heartbeat_timeout")
    static Map<String, Object> sleepPastHeartbeatTimeout(TaskContext ctx, Sleep input)
            throws InterruptedException {
        int runs = Seen.count("run", ctx.workflowId());
        var limit = ctx.heartbeatTimeout();
        var sleep = Duration.ofSeconds(input.seconds());
        Thread.sleep(sleep);
        return object(
                "runs",
                runs,
                "heartbeat_timeout_given",
                !limit.isZero(),
                "outlived_heartbeat_timeout",
                !limit.isZero() && sleep.compareTo(limit) > 0);
    }

    @Workflow(name = "outlive_heartbeat_timeout")
    static Map<String, Object> outliveHeartbeatTimeout(WorkflowContext ctx, Sleep input) {
        return ctx.executeTask(Heartbeats::sleepPastHeartbeatTimeout, input).await();
    }

    @Task(name = "report_progress")
    static Map<String, Object> reportProgress(TaskContext ctx, Beats input)
            throws InterruptedException {
        int runs = Seen.count("run", ctx.workflowId());
        int sent = 0;
        while (sent < input.beats()) {
            ctx.heartbeat(object("done", sent + 1, "of", input.beats()));
            sent++;
            Thread.sleep(input.intervalMs());
        }
        return object(
                "runs",
                runs,
                "beats_sent",
                sent,
                "heartbeat_timeout_secs",
                seconds(ctx.heartbeatTimeout()));
    }

    @Workflow(name = "heartbeat_from_code")
    static Map<String, Object> heartbeatFromCode(WorkflowContext ctx, Beats input) {
        return ctx.executeTask(Heartbeats::reportProgress, input)
                .heartbeatTimeout(Duration.ofSeconds(2))
                .await();
    }
}
