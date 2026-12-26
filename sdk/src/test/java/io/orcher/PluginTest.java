package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class PluginTest {
    /** The tasks of a plugin. */
    interface Echo {
        @Task(name = "plugin-echo", timeout = "1s")
        String echo(TaskContext ctx, String said);

        @Task(name = "plugin-beep")
        void beep(TaskContext ctx);
    }

    @Workflow(name = "plugin-uses")
    static String uses(WorkflowContext ctx, String said) {
        ctx.executeTask(Echo::beep).await();
        return ctx.executeTask(Echo::echo, said).await();
    }

    @Task(name = "plugin-own")
    static void own(TaskContext ctx) {}

    private record Echoes(String prefix) implements Plugin {
        @Override
        public String name() {
            return "echo";
        }

        private String echo(TaskContext ctx, String said) {
            return prefix + said;
        }

        private void beep(TaskContext ctx) {}

        @Override
        public void setup(PluginSetup setup) {
            setup.task(Echo::echo, this::echo).timeout(Duration.ofSeconds(9)).priority(3);
            setup.task(Echo::beep, this::beep);
            setup.interceptor(
                    new Interceptor() {
                        @Override
                        public Object task(TaskContext ctx, Object in, Next<TaskContext> next)
                                throws Exception {
                            Object result = next.proceed(ctx, in);
                            return result instanceof String s ? s + "!" : result;
                        }
                    });
        }
    }

    private static Plugin named(String name, Consumer<PluginSetup> setup) {
        return new Plugin() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void setup(PluginSetup to) {
                setup.accept(to);
            }
        };
    }

    private static Worker.Builder builder() {
        return Worker.builder().taskQueue("q").definitions(PluginTest.class);
    }

    @Test
    void aWorkerChecksItsPlugins() {
        builder().plugin(new Echoes("")).build();
        var twice = builder().plugin(new Echoes("")).plugin(new Echoes(""));
        String wrong = assertThrows(IllegalStateException.class, twice::build).getMessage();
        assertTrue(wrong.contains("plugin \"echo\" was added twice"), wrong);

        var same =
                builder()
                        .plugin(new Echoes(""))
                        .plugin(named("other", s -> s.task(Echo::beep, ctx -> {})));
        wrong = assertThrows(IllegalStateException.class, same::build).getMessage();
        assertTrue(wrong.contains("task \"plugin-beep\" is run twice"), wrong);
    }

    @Test
    void encryptionIsChecked() {
        byte[] key = Encryption.generateKey();
        assertEquals(32, key.length);
        assertEquals(
                "the encryption key must be 32 bytes, got 3",
                assertThrows(IllegalArgumentException.class, () -> Encryption.withKey(new byte[3]))
                        .getMessage());
        var encryption = Encryption.withKey(key).keyId("new").decryptionKey("old", key);
        assertEquals(
                "Encryption(key hidden, id \"new\", also decrypts [old])", encryption.toString());
        assertThrows(IllegalArgumentException.class, () -> encryption.keyId("old"));
        assertThrows(IllegalArgumentException.class, () -> encryption.keyId(" "));
        assertThrows(IllegalArgumentException.class, () -> encryption.decryptionKey("new", key));

        var seal = Encryption.seal(encryption, Compression.GZIP);
        assertEquals("new", seal.getKeyId());
        assertEquals(32, seal.getDecryptionKeysOrThrow("old").size());
        assertEquals("PAYLOAD_COMPRESSION_GZIP", seal.getCompression().name());
        assertTrue(Encryption.seal(null, Compression.GZIP).getEncryptionKey().isEmpty());

        assertFalse(seal.getRejectUnencrypted());
        var strict = encryption.rejectUnencrypted().keyId("newer").decryptionKey("older", key);
        assertTrue(Encryption.seal(strict, Compression.NONE).getRejectUnencrypted());
        assertTrue(strict.toString().endsWith("[old, older], rejects unencrypted)"), "" + strict);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
    void unencryptedValuesAreRejectedOnAnEngine() throws Exception {
        var encryption = Encryption.withKey(Encryption.generateKey()).keyId("test");
        var strict = encryption.rejectUnencrypted();
        assertEquals("you said secret!", writeAndRead(strict, strict));
        assertEquals("you said secret!", writeAndRead(null, encryption));
        var refused = assertThrows(OrcherException.class, () -> writeAndRead(null, strict));
        assertFalse(refused.getMessage().contains("you said"), refused.getMessage());
    }

    /** Runs a workflow with one encryption, null for none, and reads its result with another. */
    private static String writeAndRead(Encryption written, Encryption read) throws Exception {
        String server = System.getenv("ORCHER_TEST_SERVER");
        String queue = "java-" + UUID.randomUUID();
        var limit = Duration.ofSeconds(30);
        var worker =
                Worker.builder()
                        .serverUrl(server)
                        .taskQueue(queue)
                        .definitions(PluginTest.class)
                        .plugin(new Echoes("you said "));
        var writer = Client.builder().serverUrl(server);
        if (written != null) {
            worker.encryption(written);
            writer.encryption(written);
        }
        var built = worker.build();
        Thread running = Thread.ofVirtual().start(built::run);
        try (var client = writer.build();
                var reader = Client.builder().serverUrl(server).encryption(read).build()) {
            var handle =
                    client.startWorkflow(
                            PluginTest::uses, "secret", StartWorkflowOptions.taskQueue(queue));
            handle.result(limit);
            return reader.getWorkflowHandle(String.class, handle.workflowId()).result(limit);
        } finally {
            built.shutdown();
            running.join();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
    void aPluginAndEncryptionOnAnEngine() throws Exception {
        String server = System.getenv("ORCHER_TEST_SERVER");
        String queue = "java-" + UUID.randomUUID();
        var encryption = Encryption.withKey(Encryption.generateKey()).keyId("test");
        var worker =
                Worker.builder()
                        .serverUrl(server)
                        .taskQueue(queue)
                        .definitions(PluginTest.class)
                        .plugin(new Echoes("you said "))
                        .encryption(encryption)
                        .compression(Compression.GZIP)
                        .build();
        Thread running = Thread.ofVirtual().start(worker::run);
        try (var client =
                        Client.builder()
                                .serverUrl(server)
                                .encryption(encryption)
                                .compression(Compression.GZIP)
                                .build();
                var stranger = Client.connect(server)) {
            var limit = Duration.ofSeconds(30);
            var handle =
                    client.startWorkflow(
                            PluginTest::uses, "secret", StartWorkflowOptions.taskQueue(queue));
            assertEquals("you said secret!", handle.result(limit));
            var sealed = stranger.getWorkflowHandle(String.class, handle.workflowId());
            var refused = assertThrows(OrcherException.class, () -> sealed.result(limit));
            assertFalse(refused.getMessage().contains("you said"), refused.getMessage());
        } finally {
            worker.shutdown();
            running.join();
        }
    }
}
