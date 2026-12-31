package io.orcher.contract;

import io.orcher.Transport;
import io.orcher.Worker;
import java.util.Locale;

/**
 * Serves the workflows, tasks and actor that sdk-core's contract scenarios need, until it is
 * stopped. orcher-verify starts it, once for each queue it needs, and judges it. See README.md.
 */
public final class Contract {
    private Contract() {}

    static String variable(String name, String byDefault) {
        String value = System.getenv(name);
        return value == null || value.isEmpty() ? byDefault : value;
    }

    public static void main(String[] args) {
        // A worker logs only what is wrong.
        System.setProperty("java.util.logging.SimpleFormatter.format", "%4$s %5$s%6$s%n");
        java.util.logging.Logger.getLogger("").setLevel(java.util.logging.Level.WARNING);
        var builder =
                Worker.builder()
                        .serverUrl(variable("ORCHER_SERVER_URL", "http://localhost:50051"))
                        .namespace(variable("ORCHER_NAMESPACE", "contract"))
                        .taskQueue(variable("ORCHER_TASK_QUEUE", "contract"));
        String transport = variable("ORCHER_CONTRACT_TRANSPORT", "");
        if (!transport.isEmpty()) {
            builder.transport(Transport.valueOf(transport.toUpperCase(Locale.ROOT)));
        }
        String apiKey = variable("ORCHER_API_KEY", "");
        if (!apiKey.isEmpty()) {
            builder.apiKey(apiKey);
        }
        if (!variable("ORCHER_CONTRACT_NO_TASKS", "").isEmpty()) {
            builder.definitions(Cancellation.Queued.class).build().run();
            return;
        }
        var worker = builder.build();
        worker.registerActorInstance(new Probe());
        worker.run();
    }
}
