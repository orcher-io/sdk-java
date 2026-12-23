package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.ByteString;
import io.orcher.Actor;
import io.orcher.ActorContext;
import io.orcher.Operation;
import io.orcher.SharedActorContext;
import io.orcher.internal.proto.host.ActorOperation;
import io.orcher.internal.proto.host.ActorResult;
import io.orcher.internal.proto.host.DeleteState;
import io.orcher.internal.proto.host.GetState;
import io.orcher.internal.proto.host.ListStateKeys;
import io.orcher.internal.proto.host.SetState;
import io.orcher.internal.proto.host.StateDeleted;
import io.orcher.internal.proto.host.StateEntry;
import io.orcher.internal.proto.host.StateKeys;
import io.orcher.internal.proto.host.StateScope;
import io.orcher.internal.proto.host.StreamAppend;
import io.orcher.internal.proto.host.StreamAppended;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class ActorsRunnerTest {
    /** Keeps one actor's state. */
    private static final class FakeHost implements ActorsRunner.Actors {
        final Map<String, ByteString> values = new TreeMap<>();
        final List<StreamAppend> appends = new ArrayList<>();
        StateScope scope;

        @Override
        public StateEntry getState(GetState call) {
            scope = call.getScope();
            ByteString value = values.get(call.getStateKey());
            return value == null
                    ? StateEntry.getDefaultInstance()
                    : StateEntry.newBuilder().setFound(true).setValue(value).build();
        }

        @Override
        public void setState(SetState call) {
            values.put(call.getStateKey(), call.getValue());
        }

        @Override
        public StateDeleted deleteState(DeleteState call) {
            boolean deleted = values.remove(call.getStateKey()) != null;
            return StateDeleted.newBuilder().setDeleted(deleted).build();
        }

        @Override
        public StateKeys listStateKeys(ListStateKeys call) {
            return StateKeys.newBuilder()
                    .addAllKeys(
                            values.keySet().stream()
                                    .filter(key -> key.startsWith(call.getPrefix()))
                                    .toList())
                    .build();
        }

        @Override
        public StreamAppended appendStream(StreamAppend append) {
            appends.add(append);
            return StreamAppended.newBuilder().addOffsets(7).build();
        }
    }

    @Actor(name = "t-cart")
    static class Cart {
        @Operation
        int add(ActorContext ctx, String item) {
            int n = ctx.state().update("count", Integer.class, 0, count -> count + 1);
            assertEquals(7, ctx.stream("added").write(item));
            ctx.state().set("item/" + item, true);
            return n;
        }

        @Operation
        List<Boolean> empty(ActorContext ctx) {
            var had = List.of(ctx.state().delete("count"), ctx.state().delete("count"));
            ctx.state().clearAll();
            return had;
        }

        @Operation(name = "look", mode = Operation.Mode.SHARED)
        String see(SharedActorContext ctx) {
            return ctx.actorName()
                    + " "
                    + ctx.key()
                    + " "
                    + ctx.state().get("count", Integer.class).orElse(0)
                    + ctx.state().exists("item/tea")
                    + ctx.state().list("item/");
        }

        @Operation
        void errs(ActorContext ctx) {
            throw new AssertionError("oh no");
        }

        @Operation
        void waits(ActorContext ctx) throws InterruptedException {
            Thread.sleep(60_000);
        }
    }

    private final FakeHost host = new FakeHost();
    private final ActorsRunner runner =
            new ActorsRunner(
                    History.REGISTRY.actors(),
                    Map.of("t-cart", new Cart()),
                    new Codec(Codec.DEFAULT_MAPPER),
                    List.of(),
                    host);

    private String run(String operation, String input) {
        ActorResult result =
                runner.run(
                        ActorOperation.newBuilder()
                                .setOperationId("op")
                                .setExecutionId("run")
                                .setActorName("t-cart")
                                .setKey("user-1")
                                .setOperation(operation)
                                .setPayload(History.json(input))
                                .build());
        assertFalse(Thread.currentThread().isInterrupted());
        assertEquals("op run", result.getOperationId() + " " + result.getExecutionId());
        return result.hasFailure()
                ? result.getFailure().getErrorType() + ": " + result.getFailure().getMessage()
                : result.getValue().getData().toStringUtf8();
    }

    @Test
    void anOperationWorksOnItsActor() {
        assertEquals("\"t-cart user-1 0false[]\"", run("look", "null"));
        assertEquals("1", run("add", "\"tea\""));
        assertEquals("\"t-cart user-1 1true[item/tea]\"", run("look", "null"));
        assertEquals("[true,false]", run("empty", "null"));
        assertEquals("\"t-cart user-1 0false[]\"", run("look", "null"));
        assertEquals(": oh no", run("errs", "null"));
        assertEquals(
                ": this worker has no operation \"none\" on actor \"t-cart\"", run("none", "null"));
        assertTrue(run("add", "{}").startsWith("InvalidInput: "));
        assertEquals(
                StateScope.newBuilder()
                        .setActorName("t-cart")
                        .setKey("user-1")
                        .setExecutionId("run")
                        .setOperationId("op")
                        .build(),
                host.scope);
        var by = host.appends.get(0).getActorOperation();
        assertEquals("op run", by.getOperationId() + " " + by.getExecutionId());
        assertEquals(
                "\"tea\"", host.appends.get(0).getChunks(0).getData().getData().toStringUtf8());
    }

    @Test
    void aStoppingWorkerInterruptsItsOperations() {
        runner.stopAll();
        assertEquals(": sleep interrupted", run("waits", "null"));
    }

    @Test
    void howTheRegistryKnowsActors() {
        var actor = History.REGISTRY.actor(Cart.class);
        assertEquals("t-cart", actor.name);
        assertTrue(actor.create.get() instanceof Cart);
        assertEquals(
                List.of("add false", "empty false", "look true", "errs false", "waits false"),
                actor.operations().stream().map(o -> o.name + " " + o.shared).toList());
    }
}
