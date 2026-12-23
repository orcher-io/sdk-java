package io.orcher.contract;

import static io.orcher.contract.Seen.object;

import io.orcher.Actor;
import io.orcher.ActorContext;
import io.orcher.Operation;
import io.orcher.OrcherException;
import io.orcher.SharedActorContext;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** The actor of the suite. */
@Actor(name = "contract_probe")
final class Probe {
    private static final ReentrantLock EXCLUSIVE = new ReentrantLock();

    /**
     * Waits for a second one to have entered, which it does only when the two run at the same time.
     */
    @Operation(name = "shared_rendezvous", mode = Operation.Mode.SHARED)
    Map<String, Object> sharedRendezvous(SharedActorContext ctx) throws InterruptedException {
        Seen.count("entered", ctx.key());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (Seen.counted("entered", ctx.key()) < 2) {
            if (System.nanoTime() > deadline) {
                return object("observed_concurrent", false);
            }
            Thread.sleep(25);
        }
        return object("observed_concurrent", true);
    }

    @Operation(name = "exclusive_probe")
    Map<String, Object> exclusiveProbe(ActorContext ctx) throws InterruptedException {
        boolean alone = EXCLUSIVE.tryLock();
        try {
            Thread.sleep(250);
        } finally {
            if (alone) {
                EXCLUSIVE.unlock();
            }
        }
        return object("alone", alone);
    }

    /**
     * A SharedActorContext has no way to write. The cast gets around that, so that the engine is
     * what refuses.
     */
    @Operation(name = "shared_write_attempt", mode = Operation.Mode.SHARED)
    Map<String, Object> sharedWriteAttempt(SharedActorContext ctx) {
        try {
            ((ActorContext) ctx).state().set("probe", "should-be-rejected");
            return object("write_rejected", false);
        } catch (OrcherException e) {
            return object("write_rejected", true, "error", e.toString());
        }
    }

    @Operation(name = "echo_argument", mode = Operation.Mode.SHARED)
    Map<String, Object> echoArgument(SharedActorContext ctx, Object value) {
        return object("received", value);
    }

    @Operation(name = "exclusive_write_roundtrip")
    Map<String, Object> exclusiveWriteRoundtrip(ActorContext ctx, Map<String, Object> input) {
        Object written = input.get("value");
        ctx.state().set("value", written);
        Object read = ctx.state().get("value", Object.class).orElse(null);
        return object("write_ok", written.equals(read), "value", read);
    }
}
