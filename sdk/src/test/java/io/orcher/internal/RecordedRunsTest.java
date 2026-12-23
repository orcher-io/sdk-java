package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.orcher.Retry;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.TaskFailedException;
import io.orcher.Workflow;
import io.orcher.WorkflowCanceledException;
import io.orcher.WorkflowContext;
import io.orcher.internal.proto.kernel.RunActivation;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Replays runs recorded from the Rust SDK's contract suite with orcher-verify, which judges each
 * answer with sdk-core's own checks. ORCHER_VERIFY is the path of orcher-verify.
 */
class RecordedRunsTest {
    /** Those whose workflows need no more than this SDK has so far. */
    private static final Set<String> WORKFLOWS =
            Set.of("task_input_roundtrip", "sleep_once", "task_retries_exhausted", "cancel_saga");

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
        List<String> judged =
                report.lines()
                        .filter(line -> line.contains(" rust/"))
                        .filter(line -> WORKFLOWS.contains(line.strip().split("\\s+")[2]))
                        .toList();
        assertTrue(judged.stream().allMatch(line -> line.startsWith("ok")), report);
        assertEquals(10, judged.size(), report);
    }

    /** Answers framed activations, as orcher-verify's README describes. */
    static final class Runtime {
        public static void main(String[] args) throws IOException {
            Registry registry = Registry.load();
            var runner =
                    new WorkflowRunner(
                            registry.workflows(),
                            registry,
                            new Codec(Codec.DEFAULT_MAPPER),
                            null,
                            // The Rust SDK's names, from before sdk-core named steps.
                            (kind, sequence, name) -> name + "_" + sequence,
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
