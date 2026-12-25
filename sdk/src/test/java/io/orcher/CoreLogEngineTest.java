package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** What the core library logs while it works with the engine at ORCHER_TEST_SERVER. */
@EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
@Timeout(90)
class CoreLogEngineTest {
    @Workflow(name = "engine-sealed")
    static String sealed(WorkflowContext ctx, String name) {
        return "Hello, " + name;
    }

    /** A worker without the key can't run it, and must not wait in silence. */
    @Test
    void aWorkerSaysThatItCannotOpenAPayload() throws Exception {
        String server = System.getenv("ORCHER_TEST_SERVER");
        String queue = "java-" + UUID.randomUUID();
        var logged = new CompletableFuture<LogRecord>();
        var logger = Logger.getLogger("io.orcher.Core");
        var handler =
                new Handler() {
                    @Override
                    public void publish(LogRecord entry) {
                        if (entry.getMessage().contains(queue)) {
                            logged.complete(entry);
                        }
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                };
        logger.addHandler(handler);
        var encryption = Encryption.withKey(Encryption.generateKey()).keyId("test");
        var keyless = worker(server, queue).build();
        Thread running = Thread.ofVirtual().start(keyless::run);
        try (var client = Client.builder().serverUrl(server).encryption(encryption).build()) {
            var handle =
                    client.startWorkflow(
                            CoreLogEngineTest::sealed,
                            "Ada",
                            StartWorkflowOptions.taskQueue(queue));
            var entry = logged.get(60, TimeUnit.SECONDS);
            assertEquals(Level.SEVERE, entry.getLevel());
            assertTrue(
                    entry.getMessage().contains("workflow_id=" + handle.workflowId()),
                    entry.getMessage());
            handle.terminate("the test is over");
        } finally {
            logger.removeHandler(handler);
            keyless.shutdown();
            running.join(Duration.ofSeconds(20));
        }
    }

    private static Worker.Builder worker(String server, String queue) {
        return Worker.builder()
                .serverUrl(server)
                .taskQueue(queue)
                .definitions(CoreLogEngineTest.class);
    }
}
