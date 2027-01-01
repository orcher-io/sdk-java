package io.orcher;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Events, children, sessions, actors and streams, on the engine at ORCHER_TEST_SERVER. */
@EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
@SuppressWarnings("try") // a worker is only there to run
class StepsEngineTest {
    private static final Duration LIMIT = Duration.ofSeconds(60);

    private final String server = System.getenv("ORCHER_TEST_SERVER");
    private final String queue = "java-" + UUID.randomUUID();
    private final StartWorkflowOptions options = StartWorkflowOptions.taskQueue(queue);

    /** A worker that runs until it is closed. */
    private static final class Running implements AutoCloseable {
        private final Worker worker;
        private final Thread thread;
        private final ConcurrentLinkedQueue<Throwable> problems = new ConcurrentLinkedQueue<>();

        Running(Worker worker) {
            this.worker = worker;
            thread =
                    Thread.ofVirtual()
                            .uncaughtExceptionHandler((t, e) -> problems.add(e))
                            .start(worker::run);
        }

        @Override
        public void close() {
            worker.shutdown();
            assertDoesNotThrow(() -> thread.join());
            assertEquals(List.of(), List.copyOf(problems));
        }
    }

    private Worker.Builder builder(Class<?>... definitions) {
        return Worker.builder().serverUrl(server).taskQueue(queue).definitions(definitions);
    }

    record Bid(String by, int amount) {}

    /** The answers of one run of an auction. */
    interface Auction {
        @Query(name = "steps-highest")
        int highest(WorkflowContext ctx);

        @Update(name = "steps-raise")
        int raise(WorkflowContext ctx, int by);
    }

    @Workflow(name = "steps-auction")
    static List<Integer> auction(WorkflowContext ctx, int bids) {
        int[] highest = {0};
        ctx.registerQueryHandler(Auction::highest, () -> highest[0]);
        ctx.registerUpdateHandler(
                Auction::raise,
                by -> {
                    if (by <= 0) {
                        throw ApplicationException.nonRetryable("NotARaise", "bid more");
                    }
                    highest[0] += by;
                    return highest[0];
                });
        var seen = new ArrayList<Integer>();
        for (int i = 0; i < bids; i++) {
            var bid = ctx.waitForEvent("bid", Bid.class);
            highest[0] = Math.max(highest[0], bid.amount());
            seen.add(bid.amount());
        }
        boolean closed = ctx.waitForEventWithTimeout("never", Duration.ofMillis(50));
        ctx.waitForEvent("close");
        seen.add(closed ? -1 : highest[0]);
        return seen;
    }

    @Workflow(name = "steps-child")
    static String child(WorkflowContext ctx, String name) {
        if (name.isEmpty()) {
            throw ApplicationException.nonRetryable("a child needs a name", "a child needs a name");
        }
        return name + " got " + ctx.waitForEvent("word", String.class);
    }

    @Workflow(name = "steps-count-down")
    static String countDown(WorkflowContext ctx, int n) {
        if (n > 0) {
            throw ctx.restartFresh(n - 1);
        }
        return "lift-off";
    }

    @Workflow(name = "steps-parent")
    static List<String> parent(WorkflowContext ctx) {
        var seen = new ArrayList<String>();
        var one = ctx.startChildWorkflow(StepsEngineTest::child, "Ada").handle();
        one.sendEvent("word", "hello");
        seen.add(one.result());
        var other = ctx.startChildWorkflow(StepsEngineTest::child, "Bo").handle();
        other.cancel();
        try {
            seen.add(other.result());
        } catch (ChildWorkflowFailedException e) {
            seen.add("cancelled " + e.code());
        }
        try {
            seen.add(ctx.executeChildWorkflow(StepsEngineTest::child, "").await());
        } catch (ChildWorkflowFailedException e) {
            seen.add(e.reason());
        }
        seen.add(ctx.executeChildWorkflow(StepsEngineTest::countDown, 2).await());
        seen.add(ctx.patched("steps-new") ? "new" : "old");
        return seen;
    }

    @Workflow(name = "steps-listener")
    static List<Integer> listener(WorkflowContext ctx, int words) {
        var heard = new ArrayList<Integer>();
        for (int i = 0; i < words; i++) {
            heard.add(ctx.waitForEvent("word", Integer.class));
        }
        return heard;
    }

    @Workflow(name = "steps-talker")
    static List<Integer> talker(WorkflowContext ctx) {
        var child = ctx.startChildWorkflow(StepsEngineTest::listener, 4).handle();
        child.sendEvent("word", 1);
        child.sendEvent("word", 2);
        ctx.sleep(Duration.ofMillis(200)); // so that the next ones leave in another activation
        child.sendEvent("word", 3);
        child.sendEvent("word", 4);
        return child.result();
    }

    /** The engine takes two events with the same step id for one that was sent again. */
    @ParameterizedTest
    @ValueSource(ints = {0, 50})
    void aChildGetsEveryEvent(int liveRuns) throws Exception {
        var builder = builder(StepsEngineTest.class).maxLiveRuns(liveRuns);
        try (var running = new Running(builder.build());
                var client = Client.connect(server)) {
            var talker = client.startWorkflow(StepsEngineTest::talker, options);
            assertEquals(List.of(1, 2, 3, 4), talker.result(LIMIT));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 50})
    void eventsQueriesUpdatesAndChildren(int liveRuns) throws Exception {
        var builder = builder(StepsEngineTest.class).maxLiveRuns(liveRuns);
        try (var running = new Running(builder.build());
                var client = Client.connect(server)) {
            var auction = client.startWorkflow(StepsEngineTest::auction, 2, options);
            auction.sendEvent("bid", new Bid("Ada", 5));
            assertEquals(8, waitFor(auction, 3));
            assertEquals(8, auction.query(Auction::highest));
            var refused =
                    assertThrows(OrcherException.class, () -> auction.update(Auction::raise, 0));
            assertTrue(refused.getMessage().contains("bid more"), refused.getMessage());
            auction.sendEvent("bid", new Bid("Bo", 7));
            auction.sendEvent("close");
            assertEquals(List.of(5, 7, 8), auction.result(LIMIT));

            var parent = client.startWorkflow(StepsEngineTest::parent, options);
            assertEquals(
                    List.of(
                            "Ada got hello",
                            "cancelled CANCELLED",
                            "a child needs a name",
                            "lift-off",
                            "new"),
                    parent.result(LIMIT));
        }
    }

    /** Raises the bid once the workflow has the first one. */
    private static int waitFor(WorkflowHandle<?> auction, int raise) throws Exception {
        for (int i = 0; ; i++) {
            try {
                if (auction.query(Auction::highest) == 5) {
                    return auction.update(Auction::raise, raise);
                }
            } catch (ClientException e) {
                if (i > 50) {
                    throw e;
                }
            }
            assertTrue(i < 100, "the first bid was not seen");
            Thread.sleep(100);
        }
    }

    /** What a worker holds that a session's tasks share. */
    record Machine(String name) {
        @Task(name = "steps-where")
        String where(TaskContext ctx, Duration wait) throws InterruptedException {
            Thread.sleep(wait);
            return name;
        }
    }

    @Workflow(name = "steps-session")
    static List<String> session(WorkflowContext ctx) {
        var on = new ArrayList<String>();
        SessionContext used;
        try (var session =
                ctx.createSession(
                        SessionOptions.defaults().creationTimeout(Duration.ofSeconds(20)))) {
            used = session;
            for (int i = 0; i < 4; i++) {
                on.add(session.executeTask(Machine::where, Duration.ofMillis(50)).await());
            }
        }
        try {
            used.executeTask(Machine::where, Duration.ZERO);
            on.add("a complete session ran a task");
        } catch (IllegalStateException e) {
            // As it should.
        }
        if (used.isOpen()
                || !used.sessionQueue().contains("__session__")
                || used.sessionId().isEmpty()
                || used.workerIdentity().isEmpty()) {
            on.add("wrong: " + used.sessionQueue());
        }
        return on;
    }

    private Running machine(String name, int sessions) {
        var worker =
                builder(StepsEngineTest.class, Machine.class)
                        .identity(name + "-" + queue)
                        .maxSessions(sessions)
                        .build();
        worker.registerTaskInstance(new Machine(name));
        return new Running(worker);
    }

    // Two workers have room for two sessions each. Twelve workflows want one, so each worker holds
    // several at once, and each has to be given back.
    @Test
    void aSessionStaysOnOneWorker() throws Exception {
        try (var one = machine("one", 2);
                var two = machine("two", 2);
                var client = Client.connect(server)) {
            var handles = new ArrayList<WorkflowHandle<List<String>>>();
            for (int i = 0; i < 12; i++) {
                handles.add(client.startWorkflow(StepsEngineTest::session, options));
            }
            for (var handle : handles) {
                var on = handle.result(LIMIT);
                assertEquals(4, on.size(), on.toString());
                assertEquals(1, new HashSet<>(on).size(), on.toString());
            }
        }
    }

    @Workflow(name = "steps-holds")
    static String holds(WorkflowContext ctx, Duration first) {
        try (var session = ctx.createSession()) {
            session.executeTask(Machine::where, first).await();
            session.executeTask(Machine::where, Duration.ZERO).await();
            session.executeTask(Machine::where, Duration.ZERO).await();
            return session.executeTask(Machine::where, Duration.ZERO).await();
        }
    }

    // The later tasks matter: the first may be taken by a request that was open already.
    @Test
    void aSessionOutlivesAnother() throws Exception {
        try (var one = machine("one", 10);
                var client = Client.connect(server)) {
            var brief =
                    client.startWorkflow(StepsEngineTest::holds, Duration.ofMillis(500), options);
            var longer =
                    client.startWorkflow(StepsEngineTest::holds, Duration.ofSeconds(3), options);
            assertEquals("one", brief.result(LIMIT));
            assertEquals("one", longer.result(LIMIT));
        }
    }

    @Actor(name = "steps-account")
    static class Account {
        @Operation
        int deposit(ActorContext ctx, int amount) throws InterruptedException {
            if (amount < 0) {
                throw ApplicationException.nonRetryable("Negative", "an amount is above zero");
            }
            // Two at once would both read the same balance.
            int balance = ctx.state().get("balance", Integer.class).orElse(0);
            Thread.sleep(5);
            ctx.stream("ledger").write(amount);
            ctx.state().set("balance", balance + amount);
            return balance + amount;
        }

        @Operation(mode = Operation.Mode.SHARED)
        int balance(SharedActorContext ctx) {
            return ctx.state().get("balance", Integer.class).orElse(0);
        }
    }

    @Task(name = "steps-tell")
    static int tell(TaskContext ctx, List<String> words) {
        for (int i = 0; i < words.size(); i++) {
            long offset = ctx.stream("tokens").write(words.get(i));
            if (offset != i) {
                throw new IllegalStateException("word " + i + " was written at " + offset);
            }
        }
        return words.size();
    }

    @Workflow(name = "steps-tells")
    static int tells(WorkflowContext ctx, int runs) {
        int n = ctx.executeTask(StepsEngineTest::tell, List.of("Good", " day")).await();
        if (runs > 1) {
            throw ctx.restartFresh(runs - 1);
        }
        return n;
    }

    private static String read(StreamReader reader) {
        var text = new StringBuilder();
        for (StreamChunk chunk : reader) {
            text.append(chunk.value(String.class));
        }
        return text.toString();
    }

    @Test
    void actorsAndStreams() throws Exception {
        try (var running = new Running(builder(StepsEngineTest.class, Account.class).build());
                var client = Client.connect(server)) {
            var account = client.actor(Account.class, queue);
            // The worker registers its actors as it starts. The engine may also give the first call
            // to a worker of an earlier test that has stopped, so it gets little time.
            var first = account.timeout(Duration.ofSeconds(2));
            for (int i = 0; ; i++) {
                try {
                    assertEquals(0, first.invoke(Account::balance));
                    break;
                } catch (ClientException e) {
                    if (i == 50) {
                        throw e;
                    }
                    Thread.sleep(200);
                }
            }
            var wrong = new ConcurrentLinkedQueue<Throwable>();
            var deposits = new ArrayList<Thread>();
            for (int i = 0; i < 10; i++) {
                deposits.add(
                        Thread.ofVirtual()
                                .uncaughtExceptionHandler((t, e) -> wrong.add(e))
                                .start(() -> account.invoke(Account::deposit, 5)));
            }
            for (Thread deposit : deposits) {
                deposit.join();
            }
            assertEquals(List.of(), List.copyOf(wrong));
            assertEquals(50, account.invoke(Account::balance));
            assertEquals(
                    0, client.actor(Account.class, "another-" + queue).invoke(Account::balance));
            var failed =
                    assertThrows(
                            ActorOperationFailedException.class,
                            () -> account.invoke(Account::deposit, -1));
            assertTrue(
                    failed.getMessage().contains("an amount is above zero"), failed.getMessage());
            assertEquals(ErrorCode.ACTOR_OPERATION_FAILED, failed.code());
            assertEquals(queue, failed.key());
            assertEquals("deposit", failed.operation());

            var ledger = account.stream("ledger");
            String operation = "";
            for (int i = 0; i < 10; i++) {
                var chunk = ledger.next(LIMIT).orElseThrow();
                assertEquals(5, chunk.value(Integer.class));
                assertEquals(i, chunk.offset());
                operation = chunk.operationId();
            }
            int entries = 0;
            for (StreamChunk chunk : account.operationStream("ledger", operation)) {
                assertEquals(operation, chunk.operationId());
                entries++;
            }
            assertEquals(1, entries);

            var handle = client.startWorkflow(StepsEngineTest::tells, 2, options);
            assertEquals("Good dayGood day", read(handle.stream("tokens")), "both runs");
            assertEquals(" day", read(handle.stream("tokens").fromOffset(1).thisRunOnly()));
            var late =
                    assertThrows(
                            ClientException.class,
                            () -> account.stream("never").next(Duration.ofMillis(300)));
            assertEquals(ErrorCode.TIMEOUT, late.code());
            assertFalse(late.getMessage().isEmpty());
        }
    }
}
