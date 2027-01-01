package io.orcher.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.orcher.Actor;
import io.orcher.ActorContext;
import io.orcher.ActorOperationFailedException;
import io.orcher.ApplicationException;
import io.orcher.Operation;
import io.orcher.SharedActorContext;
import io.orcher.Task;
import io.orcher.TaskCanceledException;
import io.orcher.TaskContext;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class TestTaskAndActorTest {
    @Task
    static String tell(TaskContext ctx, int words) {
        for (int i = 0; i < words; i++) {
            ctx.heartbeat(i);
            ctx.stream("tokens").write("word " + i);
        }
        ctx.heartbeat();
        ctx.recordUsage(3, words).finishReason("stop").cost(0.0041, "USD");
        return ctx.workflowId() + " " + ctx.attempt() + " " + ctx.heartbeatTimeout();
    }

    @Test
    void aTask() {
        var ctx =
                TestTaskContext.builder()
                        .workflowId("w")
                        .attempt(2)
                        .heartbeatTimeout(Duration.ofSeconds(5))
                        .build();
        assertEquals("w 2 PT5S", tell(ctx, 2));
        assertEquals(3, ctx.heartbeatCount());
        assertEquals(List.of(0, 1), ctx.heartbeatDetails(Integer.class));
        assertEquals(List.of("word 0", "word 1"), ctx.streamValues("tokens", String.class));
        assertEquals(new TestTaskContext.Usage(3, 2, "stop", 0.0041, "USD"), ctx.usage());
    }

    @Test
    void aTaskIsCancelled() {
        var ctx = TestTaskContext.create();
        ctx.cancel();
        assertTrue(Thread.interrupted());
        assertTrue(ctx.isCancelled());
        assertThrows(TaskCanceledException.class, () -> tell(ctx, 1));
    }

    @Actor
    record Cart(int limit) {
        @Operation
        int add(ActorContext ctx, String item) {
            int count = ctx.state().get("count", Integer.class).orElse(0) + 1;
            if (count > limit) {
                throw new ApplicationException("CartIsFull", "the cart is full");
            }
            ctx.state().set("count", count);
            ctx.stream("added").write(ctx.key() + " " + item);
            return count;
        }

        @Operation(mode = Operation.Mode.SHARED)
        boolean isEmpty(SharedActorContext ctx) {
            return !ctx.state().exists("count");
        }

        @Operation
        void clear(ActorContext ctx) {
            ctx.state().clearAll();
        }
    }

    @Test
    void anActor() {
        var cart = TestActor.of(new Cart(3), "k");
        assertTrue(cart.invoke(Cart::isEmpty));
        assertEquals(1, cart.invoke(Cart::add, "tea"));
        assertEquals(2, cart.invoke(Cart::add, "milk"));
        assertEquals(2, cart.getState("count", Integer.class).orElseThrow());
        assertEquals(List.of("k tea", "k milk"), cart.streamValues("added", String.class));
        cart.setState("count", 3);
        var failed =
                assertThrows(
                        ActorOperationFailedException.class, () -> cart.invoke(Cart::add, "jam"));
        assertEquals("the cart is full", failed.reason());
        assertEquals("CartIsFull", failed.errorType());
        assertEquals(
                "operation \"add\" of actor \"Cart\", key \"k\", failed: the cart is full",
                failed.getMessage());
        cart.invoke(Cart::clear);
        assertTrue(cart.invoke(Cart::isEmpty));
    }
}
