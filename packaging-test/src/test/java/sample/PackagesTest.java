package sample;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.Timestamp;
import io.opentelemetry.api.OpenTelemetry;
import io.orcher.Client;
import io.orcher.ClientException;
import io.orcher.Worker;
import io.orcher.opentelemetry.MetricsInterceptor;
import io.orcher.opentelemetry.TracingInterceptor;
import io.orcher.testing.TestWorkflowEnvironment;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;

class PackagesTest {
    @Test
    void aWorkflowRuns() {
        var env = new TestWorkflowEnvironment();
        env.mockTask(Orders::charge).returns("receipt-1");
        var sent = env.mockTask(Orders::sendReceipt).returns(null);

        var order = new Orders.Order("1", "ada@example.com");
        assertEquals("receipt-1", env.executeWorkflow(Orders::checkout, order));
        assertEquals(List.of("receipt-1"), sent.calls());
    }

    /** The core library comes with the SDK: it is what says that no engine is there. */
    @Test
    void theCoreLibraryLoads() {
        try (var client = Client.connect("http://127.0.0.1:1")) {
            var failed = assertThrows(ClientException.class, client::listWorkflows);
            assertTrue(failed.getMessage().contains("connect"), failed.getMessage());
        }
    }

    /** Without OpenTelemetry's SDK, which only RunIdGenerator needs. */
    @Test
    void aWorkerTakesTheTelemetry() {
        Worker.builder()
                .taskQueue("orders")
                .interceptor(TracingInterceptor.create().sampleRatio(0.5))
                .interceptor(MetricsInterceptor.create().openTelemetry(OpenTelemetry.noop()))
                .build();
    }

    @Test
    void theProgramKeepsItsOwnProtobuf() {
        String from = Timestamp.class.getProtectionDomain().getCodeSource().getLocation().getPath();
        assertTrue(from.endsWith("protobuf-java-3.25.8.jar"), from);
    }

    /** All that the packages hold is under the SDK's own name. */
    @Test
    void thePackagesHoldNothingOfOthers() throws Exception {
        for (Class<?> one : List.of(Worker.class, TestWorkflowEnvironment.class, TracingInterceptor.class)) {
            var others = classes(one).stream().filter(c -> !c.startsWith("io/orcher/")).toList();
            assertEquals(List.of(), others);
        }
    }

    /** Workers report the version of the package they come from. */
    @Test
    void theSdkKnowsItsVersion() throws Exception {
        try (var file = Worker.class.getResourceAsStream("version.txt")) {
            String version = new String(file.readAllBytes(), StandardCharsets.UTF_8).strip();
            String jar = Worker.class.getProtectionDomain().getCodeSource().getLocation().getPath();
            assertTrue(jar.endsWith("/orcher-sdk-" + version + ".jar"), jar + " says " + version);
        }
    }

    private static List<String> classes(Class<?> one) throws Exception {
        var jar = Path.of(one.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (var file = new JarFile(jar.toFile())) {
            return file.stream()
                    .map(entry -> entry.getName())
                    .filter(name -> name.endsWith(".class"))
                    .toList();
        } catch (IOException e) {
            throw new AssertionError(jar.toString(), e);
        }
    }
}
