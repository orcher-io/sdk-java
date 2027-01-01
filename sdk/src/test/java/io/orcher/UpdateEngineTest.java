package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Updates with an id, on the engine at ORCHER_TEST_SERVER. */
class UpdateEngineTest {
    /** What a cart answers. */
    interface Cart {
        @Update(name = "update-add")
        int add(WorkflowContext ctx, String item);

        @Update(name = "update-count")
        int count(WorkflowContext ctx);

        @Update(name = "update-clear")
        int clear(WorkflowContext ctx);
    }

    @Workflow(name = "update-cart")
    static int cart(WorkflowContext ctx) {
        int[] items = {0};
        ctx.registerUpdateHandler(
                Cart::add,
                item -> {
                    if (item.isEmpty()) {
                        throw new ApplicationException("NoName", "an item needs a name");
                    }
                    return ++items[0];
                });
        ctx.registerUpdateHandler(Cart::count, () -> items[0]);
        ctx.registerUpdateHandler(Cart::clear, () -> items[0] = 0);
        ctx.waitForEvent("close");
        return items[0];
    }

    @Test
    void anIdIsNotEmpty() {
        var options = UpdateOptions.defaults();
        assertEquals("", options.updateId);
        assertEquals("tea-1", options.updateId("tea-1").updateId);
        assertThrows(IllegalArgumentException.class, () -> options.updateId(""));
    }

    // The updates are sent before a worker runs, so they still wait for an
    // answer when the next one arrives.
    @Test
    @Timeout(60)
    @EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
    void updatesUnderOneIdAreOneUpdate() throws Exception {
        String server = System.getenv("ORCHER_TEST_SERVER");
        String queue = "java-" + UUID.randomUUID();
        Executor threads = task -> Thread.ofVirtual().start(task);
        try (var client = Client.connect(server)) {
            var start = StartWorkflowOptions.taskQueue(queue);
            var named = client.startWorkflow(UpdateEngineTest::cart, start);
            var unnamed = client.startWorkflow(UpdateEngineTest::cart, start);
            List<CompletableFuture<Integer>> underIds =
                    Stream.of("tea-1", "tea-1", "tea-2")
                            .map(UpdateOptions.defaults()::updateId)
                            .map(
                                    options ->
                                            CompletableFuture.supplyAsync(
                                                    () -> named.update(Cart::add, "tea", options),
                                                    threads))
                            .toList();
            List<CompletableFuture<Integer>> underNone =
                    Stream.of(1, 2)
                            .map(
                                    i ->
                                            CompletableFuture.supplyAsync(
                                                    () -> unnamed.update(Cart::add, "tea"),
                                                    threads))
                            .toList();
            Thread.sleep(Duration.ofSeconds(1));

            var worker =
                    Worker.builder()
                            .serverUrl(server)
                            .taskQueue(queue)
                            .definitions(UpdateEngineTest.class)
                            .build();
            Thread running = Thread.ofVirtual().start(worker::run);
            try {
                // tea-1 is the first or the second item, and both its calls get the same answer.
                var answers = underIds.stream().map(CompletableFuture::join).sorted().toList();
                assertTrue(
                        List.of(List.of(1, 1, 2), List.of(1, 2, 2)).contains(answers),
                        answers::toString);
                assertEquals(
                        List.of(1, 2),
                        underNone.stream().map(CompletableFuture::join).sorted().toList());

                var failed =
                        assertThrows(
                                UpdateFailedException.class, () -> named.update(Cart::add, ""));
                assertEquals(ErrorCode.UPDATE_FAILED, failed.code());
                assertEquals("an item needs a name", failed.reason());
                assertEquals(named.workflowId(), failed.workflowId());

                var id = UpdateOptions.defaults().updateId("other");
                assertEquals(2, named.update(Cart::count, id));
                named.update(Cart::clear, id.updateId("clear"));
                assertEquals(0, named.update(Cart::count));
                named.sendEvent("close");
                assertEquals(0, named.result());
                unnamed.sendEvent("close");
                unnamed.result();
            } finally {
                worker.shutdown();
                running.join();
            }
        }
    }
}
