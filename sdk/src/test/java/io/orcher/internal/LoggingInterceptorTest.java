package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.orcher.Interceptor;
import io.orcher.LoggingInterceptor;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import io.orcher.WorkflowRef;
import io.orcher.internal.proto.host.ActorOperation;
import io.orcher.internal.proto.host.TaskAssignment;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoggingInterceptorTest {
    private final List<String> seen = new ArrayList<>();
    // Held here, since Java forgets a logger that nothing refers to.
    private final List<Logger> loggers =
            List.of(
                    Logger.getLogger("io.orcher.Workflow"),
                    Logger.getLogger("io.orcher.Task"),
                    Logger.getLogger("io.orcher.Actor"));
    private final Handler handler =
            new Handler() {
                @Override
                public void publish(LogRecord entry) {
                    // The worker's own lines about failures are warnings.
                    if (entry.getLevel() != java.util.logging.Level.WARNING) {
                        seen.add(
                                entry.getLevel()
                                        + " "
                                        + entry.getMessage()
                                                .replaceAll("after [0-9.]+ s", "after"));
                    }
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            };

    @BeforeEach
    void listen() {
        loggers.forEach(logger -> logger.addHandler(handler));
    }

    @AfterEach
    void stopListening() {
        loggers.forEach(logger -> logger.removeHandler(handler));
    }

    private List<String> seen() {
        var lines = List.copyOf(seen);
        seen.clear();
        return lines;
    }

    @Workflow(name = "logged")
    static String logged(WorkflowContext ctx, String how) {
        ctx.sleep(Duration.ofSeconds(1));
        return switch (how) {
            case "fail" -> throw new IllegalStateException("no stock");
            case "restart" -> throw ctx.restartFresh("done");
            default -> how;
        };
    }

    @Task(name = "logged-task")
    static String task(TaskContext ctx, String how) {
        if (how.equals("fail")) {
            throw new IllegalStateException("no stock");
        }
        return how;
    }

    private static <I, O> History history(
            WorkflowRef.Function<I, O> workflow, String input, Interceptor interceptor) {
        return new History(workflow, input, Duration.ofSeconds(10), List.of(interceptor));
    }

    @Test
    void aRunIsLoggedOnceHoweverItIsReplayed() {
        for (boolean hold : new boolean[] {false, true}) {
            var history =
                    history(LoggingInterceptorTest::logged, "\"ok\"", LoggingInterceptor.create());
            String timer = history.next(hold).get(0);
            assertEquals(
                    List.of("INFO workflow \"logged\" started, workflow id w, run id r"), seen());
            history.replayed();
            history.next(false);
            assertEquals(List.of(), seen());
            history.fire(timer);
            history.next(false);
            assertEquals(
                    List.of("INFO workflow \"logged\" completed after, workflow id w, run id r"),
                    seen());
        }
    }

    @Test
    void anEndSaysHowItWas() {
        assertEquals(
                "SEVERE workflow \"logged\" failed after, workflow id w, run id r:"
                        + " java.lang.IllegalStateException: no stock",
                end("\"fail\"", false));
        assertEquals(
                "INFO workflow \"logged\" restarted fresh after, workflow id w, run id r",
                end("\"restart\"", false));
        assertEquals(
                "INFO workflow \"logged\" cancelled after, workflow id w, run id r",
                end("\"ok\"", true));
    }

    private String end(String input, boolean cancel) {
        var history = history(LoggingInterceptorTest::logged, input, LoggingInterceptor.create());
        String timer = history.next(false).get(0);
        history.replayed();
        if (cancel) {
            history.cancel();
        } else {
            history.fire(timer);
        }
        history.next(false);
        var lines = seen();
        assertEquals(2, lines.size(), lines.toString());
        return lines.get(1);
    }

    private List<String> runTask(String input, Interceptor interceptor) {
        new TaskRunner(
                        History.REGISTRY.tasks(),
                        Map.of(),
                        new Codec(Codec.DEFAULT_MAPPER),
                        List.of(interceptor),
                        new TaskRunnerTest.FakeHost())
                .run(
                        TaskAssignment.newBuilder()
                                .setTaskType("logged-task")
                                .setTaskId("t")
                                .setAttempt(2)
                                .addInput(History.json(input))
                                .build());
        return seen();
    }

    @Test
    void valuesAreLoggedOnlyWhenAsked() {
        String ids = ", attempt 2, task id t, workflow id , run id ";
        assertEquals(
                List.of(
                        "INFO task \"logged-task\" started" + ids,
                        "INFO task \"logged-task\" completed after" + ids),
                runTask("\"secret\"", LoggingInterceptor.create()));
        // "é" is two bytes, and is not cut in half.
        assertEquals(
                List.of(
                        "INFO task \"logged-task\" started" + ids + ", input \"caf...",
                        "INFO task \"logged-task\" completed after" + ids + ", output \"café\""),
                runTask(
                        "\"café\"",
                        LoggingInterceptor.create().logInput().logOutput().maxInputLength(5)));
        assertEquals(
                "SEVERE task \"logged-task\" failed after"
                        + ids
                        + ": java.lang.IllegalStateException: no stock",
                runTask("\"fail\"", LoggingInterceptor.create().logOutput()).get(1));
        assertThrows(
                IllegalArgumentException.class,
                () -> LoggingInterceptor.create().maxOutputLength(0));
    }

    @Test
    void anOperationIsLogged() {
        new ActorsRunner(
                        History.REGISTRY.actors(),
                        Map.of("within-actor", new InterceptorsTest.Room()),
                        new Codec(Codec.DEFAULT_MAPPER),
                        List.of(LoggingInterceptor.create()),
                        (ActorsRunner.Actors) null)
                .run(
                        ActorOperation.newBuilder()
                                .setActorName("within-actor")
                                .setKey("k")
                                .setOperation("enter")
                                .setExecutionId("e")
                                .setPayload(History.json("1"))
                                .build());
        String where = " on actor \"within-actor\", key \"k\", execution id e";
        assertEquals(
                List.of(
                        "INFO operation \"enter\" started" + where,
                        "INFO operation \"enter\" completed after" + where),
                seen());
    }

    @Test
    void codeThatIsPutAsideIsReplaying() {
        var ends = new ArrayList<Boolean>();
        var history =
                history(
                        LoggingInterceptorTest::logged,
                        "\"ok\"",
                        new Interceptor() {
                            @Override
                            public Object workflow(
                                    WorkflowContext ctx, Object input, Next<WorkflowContext> next)
                                    throws Exception {
                                try {
                                    return next.proceed(ctx, input);
                                } finally {
                                    ends.add(ctx.isReplaying());
                                }
                            }
                        });
        String timer = history.next(false).get(0);
        assertEquals(List.of(true), ends);
        history.replayed();
        history.fire(timer);
        history.next(false);
        assertEquals(List.of(true, false), ends);
        assertTrue(seen().isEmpty());
    }
}
