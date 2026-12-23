package io.orcher.testing;

import com.google.protobuf.ByteString;
import io.orcher.StreamWriter;
import io.orcher.TaskContext;
import io.orcher.UsageRecord;
import io.orcher.internal.Attempt;
import io.orcher.internal.Codec;
import io.orcher.internal.TaskRunner;
import io.orcher.internal.Times;
import io.orcher.internal.proto.host.TaskAssignment;
import io.orcher.internal.proto.host.TaskHeartbeat;
import io.orcher.internal.proto.host.TaskOutcome;
import io.orcher.internal.proto.kernel.RunRef;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The context to call a task with, which sees what the task does with it.
 *
 * <pre>{@code
 * var ctx = TestTaskContext.builder().attempt(2).build();
 * assertEquals("receipt-1", Orders.charge(ctx, order));
 * assertEquals(1, ctx.heartbeatCount());
 * }</pre>
 */
public final class TestTaskContext implements TaskContext {
    private static final Codec CODEC = new Codec(Codec.DEFAULT_MAPPER);

    private final Memory memory = new Memory();
    private final Attempt attempt;

    private TestTaskContext(TaskAssignment assignment) {
        attempt = new Attempt(assignment, CODEC, memory);
    }

    /** A context of the first attempt, with ids such as "test-workflow". */
    public static TestTaskContext create() {
        return builder().build();
    }

    /** Sets up a context. */
    public static Builder builder() {
        return new Builder();
    }

    /** Says what the task sees. */
    public static final class Builder {
        private final RunRef.Builder run =
                RunRef.newBuilder()
                        .setWorkflowId("test-workflow")
                        .setRunId("test-run")
                        .setTaskQueue("test")
                        .setNamespace("default");
        private final TaskAssignment.Builder assignment =
                TaskAssignment.newBuilder()
                        .setToken(ByteString.copyFromUtf8("test"))
                        .setTaskId("test-task")
                        .setTaskType("test")
                        .setAttempt(1);

        private Builder() {}

        /** The id of the workflow that called the task. */
        public Builder workflowId(String id) {
            run.setWorkflowId(id);
            return this;
        }

        /** The id of the run that called the task. */
        public Builder runId(String id) {
            run.setRunId(id);
            return this;
        }

        /** The task's id in its run. */
        public Builder taskId(String id) {
            assignment.setTaskId(id);
            return this;
        }

        /** Which attempt it is, from 1. */
        public Builder attempt(int attempt) {
            if (attempt < 1) {
                throw new IllegalArgumentException("an attempt is 1 or more, got " + attempt);
            }
            assignment.setAttempt(attempt);
            return this;
        }

        /** What the task sees as its heartbeat timeout. Nothing enforces it in a test. */
        public Builder heartbeatTimeout(Duration timeout) {
            assignment.setHeartbeatTimeout(Times.of(timeout));
            return this;
        }

        /** Makes the context, for a task that runs on this thread. */
        public TestTaskContext build() {
            return new TestTaskContext(assignment.setRun(run).build());
        }
    }

    /**
     * Asks the task to stop, as when its workflow is cancelled. It interrupts the thread that made
     * the context.
     */
    public void cancel() {
        attempt.stop(Attempt.Stop.CANCELLED);
    }

    /** How many heartbeats the task sent. */
    public int heartbeatCount() {
        synchronized (memory) {
            return memory.heartbeats;
        }
    }

    /** The details of each heartbeat that had some, in order. */
    public <T> List<T> heartbeatDetails(Class<T> type) {
        synchronized (memory) {
            return MemoryStreams.read(CODEC, memory.details, type, "a heartbeat's details");
        }
    }

    /** What the task wrote to a stream, in order. */
    public <T> List<T> streamValues(String stream, Class<T> type) {
        return memory.values(CODEC, stream, type);
    }

    /** The tokens and the cost that the task recorded. */
    public Usage usage() {
        var outcome = TaskOutcome.newBuilder();
        attempt.addTo(outcome);
        var usage = outcome.getUsage();
        return new Usage(
                usage.getInputTokens(),
                usage.getOutputTokens(),
                usage.getFinishReason(),
                usage.getCostMicros() / 1e6,
                usage.getCurrency());
    }

    /**
     * What a task recorded with {@link TaskContext#recordUsage}, all of it added up.
     *
     * @param finishReason empty when the task gave none
     * @param currency empty when the task gave no cost
     */
    public record Usage(
            long inputTokens,
            long outputTokens,
            String finishReason,
            double cost,
            String currency) {}

    private static final class Memory extends MemoryStreams implements TaskRunner.Reports {
        private int heartbeats;
        private final List<ByteString> details = new ArrayList<>();

        @Override
        public boolean awaitTaskCancelled(byte[] token) {
            return false;
        }

        @Override
        public synchronized boolean heartbeat(TaskHeartbeat heartbeat) {
            heartbeats++;
            if (heartbeat.hasDetails()) {
                details.add(heartbeat.getDetails().getData());
            }
            return false;
        }
    }

    @Override
    public String workflowId() {
        return attempt.workflowId();
    }

    @Override
    public String runId() {
        return attempt.runId();
    }

    @Override
    public String taskId() {
        return attempt.taskId();
    }

    @Override
    public String taskType() {
        return attempt.taskType();
    }

    @Override
    public int attempt() {
        return attempt.attempt();
    }

    @Override
    public boolean isCancelled() {
        return attempt.isCancelled();
    }

    @Override
    public Duration heartbeatTimeout() {
        return attempt.heartbeatTimeout();
    }

    @Override
    public void heartbeat() {
        attempt.heartbeat();
    }

    @Override
    public void heartbeat(Object details) {
        attempt.heartbeat(details);
    }

    @Override
    public UsageRecord recordUsage(long inputTokens, long outputTokens) {
        return attempt.recordUsage(inputTokens, outputTokens);
    }

    @Override
    public void recordRateLimitUse(long used) {
        attempt.recordRateLimitUse(used);
    }

    @Override
    public StreamWriter stream(String name) {
        return attempt.stream(name);
    }
}
