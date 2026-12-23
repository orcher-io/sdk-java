package sample;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.Timestamp;
import io.orcher.Worker;
import io.orcher.testing.TestWorkflowEnvironment;
import java.io.IOException;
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

    @Test
    void theProgramKeepsItsOwnProtobuf() {
        String from = Timestamp.class.getProtectionDomain().getCodeSource().getLocation().getPath();
        assertTrue(from.endsWith("protobuf-java-3.25.8.jar"), from);
    }

    /** All that the packages hold is under the SDK's own name. */
    @Test
    void thePackagesHoldNothingOfOthers() throws Exception {
        for (Class<?> one : List.of(Worker.class, TestWorkflowEnvironment.class)) {
            var others = classes(one).stream().filter(c -> !c.startsWith("io/orcher/")).toList();
            assertEquals(List.of(), others);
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
