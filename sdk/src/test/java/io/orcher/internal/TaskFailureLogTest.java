package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.orcher.ApplicationException;
import io.orcher.Interceptor;
import io.orcher.LoggingInterceptor;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.internal.proto.host.TaskAssignment;
import io.orcher.internal.proto.kernel.RunRef;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class TaskFailureLogTest {
    private static final String IDS = ", attempt 2, task id t, workflow id w, run id r: ";

    private final List<String> seen = new ArrayList<>();
    private final Logger logger = Logger.getLogger("io.orcher.Task");
    private final Handler handler =
            new Handler() {
                @Override
                public void publish(LogRecord entry) {
                    seen.add(
                            entry.getLevel()
                                    + " "
                                    + entry.getMessage()
                                    + (entry.getThrown() == null ? "" : " (with its stack)"));
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            };

    @BeforeEach
    void listen() {
        handler.setLevel(Level.ALL);
        logger.addHandler(handler);
    }

    @AfterEach
    void stopListening() {
        logger.removeHandler(handler);
        logger.setLevel(null);
    }

    @Task
    static void failing(TaskContext ctx, String how) throws Exception {
        switch (how) {
            case "declined" -> throw new ApplicationException("Declined", "card declined");
            case "mistake" -> throw new AssertionError("oh no");
            case "slow" -> Thread.sleep(60_000);
            case "bug" -> throw new IllegalStateException("no stock");
            case "lines" -> throw new IllegalStateException("no\r\nstock\u2028\u001b[0m");
            default -> {}
        }
    }

    private List<String> run(
            String how, TaskRunnerTest.FakeHost host, Interceptor... interceptors) {
        return runTask("failing", how, host, interceptors);
    }

    private List<String> runTask(
            String task, String how, TaskRunnerTest.FakeHost host, Interceptor... interceptors) {
        new TaskRunner(
                        History.REGISTRY.tasks(),
                        Map.of(),
                        new Codec(Codec.DEFAULT_MAPPER),
                        List.of(interceptors),
                        host)
                .run(
                        TaskAssignment.newBuilder()
                                .setTaskType(task)
                                .setTaskId("t")
                                .setAttempt(2)
                                .setRun(RunRef.newBuilder().setWorkflowId("w").setRunId("r"))
                                .setAttemptTimeout(Times.of(Duration.ofMillis(200)))
                                .addInput(History.json("\"" + how + "\""))
                                .build());
        var lines = List.copyOf(seen);
        seen.clear();
        return lines;
    }

    private List<String> run(String how) {
        return run(how, new TaskRunnerTest.FakeHost());
    }

    @Test
    void aFailedAttemptIsOneLine() {
        String failed = "WARNING task \"failing\" failed" + IDS;
        assertEquals(List.of(), run("fine"));
        assertEquals(List.of(failed + "java.lang.IllegalStateException: no stock"), run("bug"));
        assertEquals(
                List.of(failed + "io.orcher.ApplicationException: card declined"), run("declined"));
        assertEquals(
                List.of(
                        failed
                                + "the attempt ran longer than its timeout of PT0.2S: sleep"
                                + " interrupted"),
                run("slow"));
    }

    @Test
    void aLineBreakInAnErrorStartsNoNewLine() {
        String error = "java.lang.IllegalStateException: no\\r\\nstock\\u2028\\u001B[0m";
        assertEquals(List.of("WARNING task \"failing\" failed" + IDS + error), run("lines"));
        var lines = run("lines", new TaskRunnerTest.FakeHost(), LoggingInterceptor.create());
        assertEquals(2, lines.size(), lines::toString);
        assertEquals(true, lines.get(1).endsWith(": " + error), lines::toString);
    }

    @Test
    void itsStackIsThereForAnErrorAndWhenAskedFor() {
        String failed = "WARNING task \"failing\" failed" + IDS;
        assertEquals(
                List.of(failed + "java.lang.AssertionError: oh no (with its stack)"),
                run("mistake"));
        logger.setLevel(Level.FINE);
        assertEquals(
                List.of(failed + "java.lang.IllegalStateException: no stock (with its stack)"),
                run("bug"));
    }

    @Test
    void theLoggingInterceptorTakesOver() {
        var host = new TaskRunnerTest.FakeHost();
        var lines = run("bug", host, LoggingInterceptor.create());
        assertEquals(2, lines.size(), lines::toString);
        assertEquals(true, lines.get(1).startsWith("SEVERE "), lines::toString);
        // Its line has no stack, so the worker still gives the one of an Error.
        lines = run("mistake", host, LoggingInterceptor.create());
        assertEquals(3, lines.size(), lines::toString);
        assertEquals(true, lines.get(2).endsWith("oh no (with its stack)"), lines::toString);
    }

    @Test
    void aTaskTheWorkerDoesNotHaveIsLogged() {
        assertEquals(
                List.of(
                        "WARNING task \"unknown\" failed"
                                + IDS
                                + "this worker has no task \"unknown\""),
                runTask(
                        "unknown",
                        "fine",
                        new TaskRunnerTest.FakeHost(),
                        LoggingInterceptor.create()));
    }

    @Test
    void aCancelledTaskIsNotAFailure() {
        var host = new TaskRunnerTest.FakeHost();
        host.cancel.countDown();
        assertEquals(List.of(), run("slow", host));
    }
}
