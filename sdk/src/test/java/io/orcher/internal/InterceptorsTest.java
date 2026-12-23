package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.orcher.Actor;
import io.orcher.ActorContext;
import io.orcher.Interceptor;
import io.orcher.Operation;
import io.orcher.SharedActorContext;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import io.orcher.internal.proto.host.ActorOperation;
import io.orcher.internal.proto.host.TaskAssignment;
import io.orcher.internal.proto.kernel.Failure;
import io.orcher.internal.proto.kernel.Payload;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InterceptorsTest {
    @Task(name = "within-task")
    static List<String> task(TaskContext ctx, int n) {
        return List.of("task " + n);
    }

    @Task(name = "within-nothing")
    static void nothing(TaskContext ctx) {}

    @Actor(name = "within-actor")
    static class Room {
        @Operation
        List<String> enter(ActorContext ctx, int n) {
            return List.of(ctx.key() + " " + n);
        }
    }

    /** Puts its name around what runs. */
    private record Tell(String name) implements Interceptor {
        private <C> Object around(C ctx, Object input, Next<C> next) throws Exception {
            var said = new ArrayList<Object>();
            said.add(name);
            said.addAll((List<?>) next.proceed(ctx, (Integer) input + 1));
            said.add(name);
            return said;
        }

        @Override
        public Object task(TaskContext ctx, Object input, Next<TaskContext> next) throws Exception {
            return around(ctx, input, next);
        }

        @Override
        public Object operation(SharedActorContext ctx, Object input, Next<SharedActorContext> next)
                throws Exception {
            return around(ctx, input, next);
        }
    }

    private static String runTask(String name, String input, Interceptor... interceptors) {
        var outcome =
                new TaskRunner(
                                History.REGISTRY.tasks(),
                                Map.of(),
                                new Codec(Codec.DEFAULT_MAPPER),
                                List.of(interceptors),
                                new TaskRunnerTest.FakeHost())
                        .run(
                                TaskAssignment.newBuilder()
                                        .setTaskType(name)
                                        .addInput(History.json(input))
                                        .build());
        return said(outcome.getValue(), outcome.getFailure());
    }

    private static String said(Payload value, Failure failure) {
        return failure.getMessage().isEmpty()
                ? value.getData().toStringUtf8()
                : failure.getErrorType() + ": " + failure.getMessage();
    }

    private static Interceptor gives(Object input, Object result) {
        return new Interceptor() {
            @Override
            public Object task(TaskContext ctx, Object given, Next<TaskContext> next)
                    throws Exception {
                Object did = next.proceed(ctx, input);
                return result == null ? did : result;
            }
        };
    }

    @Test
    void theFirstIsOutermost() {
        assertEquals(
                "[\"a\",\"b\",\"task 3\",\"b\",\"a\"]",
                runTask("within-task", "1", new Tell("a"), new Tell("b")));
        var result =
                new ActorsRunner(
                                History.REGISTRY.actors(),
                                Map.of("within-actor", new Room()),
                                new Codec(Codec.DEFAULT_MAPPER),
                                List.of(new Tell("a")),
                                (ActorsRunner.Actors) null)
                        .run(
                                ActorOperation.newBuilder()
                                        .setActorName("within-actor")
                                        .setKey("k")
                                        .setOperation("enter")
                                        .setPayload(History.json("1"))
                                        .build());
        assertEquals("[\"a\",\"k 2\",\"a\"]", said(result.getValue(), result.getFailure()));
    }

    @Test
    void typesAreKept() {
        assertEquals(
                "InvalidInput: the input of task \"within-task\": an interceptor gave a"
                        + " java.lang.String where a java.lang.Integer belongs",
                runTask("within-task", "1", gives("text", null)));
        assertEquals(
                "InvalidResult: the result of task \"within-task\": an interceptor gave a"
                        + " java.lang.Integer where a java.util.List<java.lang.String> belongs",
                runTask("within-task", "1", gives(1, 2)));
        assertTrue(
                runTask("within-nothing", "null", gives(null, 2))
                        .contains("where nothing belongs"));
        assertEquals("null", runTask("within-nothing", "null", gives(null, null)));
    }

    @Workflow(name = "within-workflow")
    static int workflow(WorkflowContext ctx, int n) {
        return ctx.executeTask(InterceptorsTest::task, n).await().size();
    }

    @Test
    void aWorkflowRunsWithin() {
        var seen = new ArrayList<Object>();
        Interceptor note =
                new Interceptor() {
                    @Override
                    public Object workflow(
                            WorkflowContext ctx, Object input, Next<WorkflowContext> next)
                            throws Exception {
                        seen.add(ctx.workflowType() + " " + input);
                        return next.proceed(ctx, 7);
                    }
                };
        var history =
                new History(InterceptorsTest::workflow, "1", Duration.ofSeconds(10), List.of(note));
        assertEquals(
                "7",
                history.runner
                        .answer(history.activation(false).build())
                        .getCommands()
                        .getCommands(0)
                        .getRunTask()
                        .getInput(0)
                        .getData()
                        .toStringUtf8());
        assertEquals(List.of("within-workflow 1"), seen);
    }
}
