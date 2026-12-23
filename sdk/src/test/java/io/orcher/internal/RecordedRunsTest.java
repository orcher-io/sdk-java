package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.orcher.ChildWorkflowFailedException;
import io.orcher.Retry;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.TaskFailedException;
import io.orcher.Workflow;
import io.orcher.WorkflowCanceledException;
import io.orcher.WorkflowContext;
import io.orcher.internal.proto.kernel.RunActivation;
import io.orcher.internal.proto.kernel.RunRef;
import io.orcher.internal.proto.kernel.RunStarted;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Replays runs recorded from the Rust SDK's contract suite with orcher-verify, which judges each
 * answer with sdk-core's own checks. ORCHER_VERIFY is the path of orcher-verify.
 */
class RecordedRunsTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "ORCHER_VERIFY", matches = ".+")
    void recordedRunsReplay() throws Exception {
        Process verify =
                new ProcessBuilder(
                                System.getenv("ORCHER_VERIFY"),
                                "vectors",
                                "--sdk",
                                "rust",
                                "--timeout",
                                "10",
                                "--runtime",
                                ProcessHandle.current().info().command().orElseThrow(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                Runtime.class.getName())
                        .redirectErrorStream(true)
                        .start();
        String report = new String(verify.getInputStream().readAllBytes());
        verify.waitFor();
        List<String> judged = report.lines().filter(line -> line.contains(" rust/")).toList();
        assertTrue(judged.stream().allMatch(line -> line.startsWith("ok")), report);
        assertEquals(23, judged.size(), report);
    }

    /** Answers framed activations, as orcher-verify's README describes. */
    static final class Runtime {
        public static void main(String[] args) throws IOException {
            Registry registry = Registry.load();
            var runner =
                    new WorkflowRunner(
                            registry.workflows(),
                            registry.queries(),
                            registry.updates(),
                            registry,
                            List.of(),
                            new Codec(Codec.DEFAULT_MAPPER),
                            List.of(),
                            null,
                            // The Rust SDK's names, from before sdk-core named steps.
                            new StepNames() {
                                @Override
                                public String name(Kind kind, long sequence, String name) {
                                    return name + "_" + sequence;
                                }

                                @Override
                                public String child(
                                        RunRef parent, RunStarted started, long sequence) {
                                    return parent.getWorkflowId() + "-child-" + sequence;
                                }
                            },
                            Duration.ofSeconds(10));
            var in = new DataInputStream(System.in);
            var out = new DataOutputStream(System.out);
            while (true) {
                int length;
                try {
                    length = in.readInt();
                } catch (EOFException e) {
                    return;
                }
                var activation = RunActivation.parseFrom(in.readNBytes(length));
                byte[] answer = runner.answer(activation).toByteArray();
                out.writeInt(answer.length);
                out.write(answer);
                out.flush();
            }
        }
    }

    // The contract suite's workflows, as the Rust SDK's catalog writes them.

    record Nothing() {}

    record Value(String value) {}

    record Echoed(String echoed) {}

    @Task(name = "echo_task")
    static Echoed echo(TaskContext ctx, Value in) {
        return new Echoed(in.value);
    }

    @Workflow(name = "task_input_roundtrip")
    static Echoed roundtrip(WorkflowContext ctx, Value in) {
        return ctx.executeTask(RecordedRunsTest::echo, in).await();
    }

    record Number(int n) {}

    record Doubled(int child_saw, int doubled) {}

    /** The child workflows, which other runs of the suite recorded. */
    interface Kids {
        @Workflow(name = "contract_child")
        Doubled twice(WorkflowContext ctx, Number in);

        @Workflow(name = "failing_child")
        Nothing failing(WorkflowContext ctx, Nothing in);
    }

    @Workflow(name = "parent_starts_child")
    static Doubled startsChild(WorkflowContext ctx, Number in) {
        return ctx.executeChildWorkflow(Kids::twice, in).await();
    }

    record ChildFailed(boolean child_failed) {}

    @Workflow(name = "parent_catches_child_failure")
    static ChildFailed catchesFailure(WorkflowContext ctx, Nothing in) {
        try {
            ctx.executeChildWorkflow(Kids::failing, in).await();
            return new ChildFailed(false);
        } catch (ChildWorkflowFailedException e) {
            return new ChildFailed(true);
        }
    }

    record Two(int first, int second) {}

    @Workflow(name = "parent_two_children_parallel")
    static Two twoChildren(WorkflowContext ctx, Nothing in) {
        var a = ctx.startChildWorkflow(Kids::twice, new Number(10)).handle();
        var b = ctx.startChildWorkflow(Kids::twice, new Number(20)).handle();
        return new Two(a.result().doubled, b.result().doubled);
    }

    record Keyed(String key) {}

    record Received(Object received, boolean timed_out) {}

    @Workflow(name = "wait_for_event_timeout")
    static Received waitsForEvent(WorkflowContext ctx, Keyed in) {
        Object value =
                ctx.waitForEventWithTimeout("contract_event", Object.class, Duration.ofSeconds(2))
                        .orElse(null);
        return new Received(value, value == null);
    }

    record Slept(boolean slept) {}

    @Workflow(name = "sleep_once")
    static Slept sleepOnce(WorkflowContext ctx, Nothing in) {
        ctx.sleep(Duration.ofSeconds(1));
        return new Slept(true);
    }

    @Task(name = "always_fail_retried", retry = 3)
    static Nothing alwaysFail(TaskContext ctx, Nothing in) {
        throw new IllegalStateException("intentional contract failure (retried)");
    }

    record Caught(boolean caught, String task_type, int attempts) {}

    @Workflow(name = "task_retries_exhausted")
    static Caught retriesExhausted(WorkflowContext ctx, Nothing in) {
        try {
            ctx.executeTask(RecordedRunsTest::alwaysFail, in).await();
            throw new IllegalStateException("the task did not fail");
        } catch (TaskFailedException e) {
            return new Caught(true, e.taskType(), e.attempts());
        }
    }

    @Task(name = "cancel_reserve", retryPolicy = @Retry(maxAttempts = 1))
    static String reserve(TaskContext ctx, Nothing in) {
        return "reserved";
    }

    @Task(name = "cancel_release", retry = 1)
    static String release(TaskContext ctx, Nothing in) {
        return "released";
    }

    record Compensated(int compensated) {}

    @Workflow(name = "cancel_saga")
    static Compensated cancelSaga(WorkflowContext ctx, Nothing in) {
        ctx.executeTask(RecordedRunsTest::reserve, in).await();
        try {
            ctx.sleep(Duration.ofMinutes(10));
            throw new IllegalStateException("the cancellation never arrived");
        } catch (WorkflowCanceledException e) {
            ctx.executeTask(RecordedRunsTest::release, in).await();
            return new Compensated(1);
        }
    }
}
