package io.orcher.contract;

import static io.orcher.contract.Seen.object;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.orcher.Client;
import io.orcher.StartWorkflowOptions;
import io.orcher.Worker;
import io.orcher.WorkflowHandle;
import io.orcher.WorkflowStatus;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks the SDK against a running engine with the scenarios that every ORCHER SDK shares. It
 * serves the catalog with a worker, has sdk-core's orcher-verify run the scenarios against it, and
 * runs itself those that need workers of its own. See README.md.
 */
@SuppressWarnings("try") // a worker is only there to serve while a scenario runs
public final class Contract {
    private static final Duration RESULT_TIMEOUT = Duration.ofSeconds(30);
    private static final String QUEUE = "contract";

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Expect(Map<String, Object> result, Map<String, Object> observed) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Scenario(String id, String kind, String workflow, Expect expect) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Scenarios(List<Scenario> scenarios) {}

    /** What a scenario did that it should not have. */
    private static final class Failed extends Exception {
        private static final long serialVersionUID = 1L;

        Failed(String message) {
            super(message);
        }
    }

    private final String serverUrl = variable("ORCHER_SERVER_URL", "http://localhost:50051");
    // Not "default": there, a child created in the wrong namespace could land in the right one by
    // luck.
    private final String namespace = variable("ORCHER_NAMESPACE", "contract");
    private final String apiKey = variable("ORCHER_API_KEY", "");

    private Contract() {}

    private static String variable(String name, String byDefault) {
        String value = System.getenv(name);
        return value == null || value.isEmpty() ? byDefault : value;
    }

    /** With a queue's name it is only a worker for that queue, which runs until it is stopped. */
    public static void main(String[] args) {
        // A worker logs only what is wrong.
        System.setProperty("java.util.logging.SimpleFormatter.format", "%4$s %5$s%6$s%n");
        java.util.logging.Logger.getLogger("").setLevel(java.util.logging.Level.WARNING);
        var contract = new Contract();
        try {
            if (args.length == 1) {
                contract.worker(args[0]).run();
            } else {
                System.exit(contract.run() ? 0 : 1);
            }
        } catch (InterruptedException | IOException | RuntimeException e) {
            e.printStackTrace();
            System.exit(2);
        }
    }

    private Worker worker(String queue, Class<?>... definitions) {
        var builder = Worker.builder().serverUrl(serverUrl).namespace(namespace).taskQueue(queue);
        if (!apiKey.isEmpty()) {
            builder.apiKey(apiKey);
        }
        if (definitions.length > 0) {
            return builder.definitions(definitions).build();
        }
        var worker = builder.build();
        worker.registerActorInstance(new Probe());
        return worker;
    }

    /** A worker that serves until it is closed. */
    private static final class Serving implements AutoCloseable {
        private final Worker worker;
        private final Thread thread;
        private volatile Throwable problem;

        Serving(Worker worker) {
            this.worker = worker;
            this.thread =
                    Thread.ofPlatform()
                            .name("worker")
                            .uncaughtExceptionHandler((t, e) -> problem = e)
                            .start(worker::run);
        }

        @Override
        public void close() {
            worker.shutdown();
            boolean interrupted = false;
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            if (problem != null) {
                throw new IllegalStateException("the worker failed", problem);
            }
        }
    }

    /** Whether every scenario passed. */
    private boolean run() throws IOException, InterruptedException {
        boolean passed = shared();
        Scenarios own;
        try (var file = Contract.class.getResourceAsStream("harness-scenarios.json")) {
            own = JsonMapper.shared().readValue(file, Scenarios.class);
        }
        System.out.printf(
                "%nthis harness: the %d scenarios that need its own workers%n",
                own.scenarios().size());
        var builder = Client.builder().serverUrl(serverUrl).namespace(namespace);
        if (!apiKey.isEmpty()) {
            builder.apiKey(apiKey);
        }
        try (var client = builder.build()) {
            for (Scenario scenario : own.scenarios()) {
                try {
                    switch (scenario.kind()) {
                        case "cancel_queued_task" -> cancelQueuedTask(client, scenario);
                        case "worker_crash" -> workerCrash(client, scenario);
                        default -> throw new Failed("the harness has no " + scenario.kind());
                    }
                    System.out.println("  PASS  " + scenario.id());
                } catch (Failed | RuntimeException e) {
                    System.out.println("  FAIL  " + scenario.id() + ": " + e.getMessage());
                    passed = false;
                }
            }
        }
        return passed;
    }

    /** The scenarios that orcher-verify runs. */
    private boolean shared() throws IOException, InterruptedException {
        System.out.println("orcher-verify: the shared contract scenarios");
        var command =
                new ArrayList<>(
                        List.of(
                                variable("ORCHER_VERIFY", "orcher-verify"),
                                "scenarios",
                                "--server-url",
                                serverUrl,
                                "--namespace",
                                namespace,
                                "--task-queue",
                                QUEUE,
                                "--sdk",
                                "java",
                                "--result-timeout",
                                "" + RESULT_TIMEOUT.toSeconds()));
        try (var serving = new Serving(worker(QUEUE))) {
            Thread.sleep(2000); // for it to register
            return new ProcessBuilder(command).inheritIO().start().waitFor() == 0;
        }
    }

    private static void within(String otherwise, BooleanSupplier check)
            throws Failed, InterruptedException {
        long deadline = System.nanoTime() + RESULT_TIMEOUT.toNanos();
        while (!check.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new Failed(otherwise);
            }
            Thread.sleep(50);
        }
    }

    private static void matches(Map<String, Object> want, Map<String, Object> got) throws Failed {
        for (var entry : want.entrySet()) {
            Object value = got.get(entry.getKey());
            if (!entry.getValue().equals(value)) {
                throw new Failed(
                        entry.getKey() + " is " + value + ", expected " + entry.getValue());
            }
        }
    }

    /**
     * Cancels a workflow that waits for a task no worker could start yet, and then starts a worker
     * that could.
     */
    private void cancelQueuedTask(Client client, Scenario scenario)
            throws Failed, InterruptedException {
        String key = "conf-" + UUID.randomUUID();
        String queue = "contract-queued-" + key;
        try (var workflows = new Serving(worker(queue, Cancellation.Queued.class))) {
            var handle =
                    client.startWorkflow(
                            Cancellation.Queued::cancelQueuedTask,
                            new Seen.Keyed(key),
                            StartWorkflowOptions.taskQueue(queue));
            within(
                    "the workflow never waited",
                    () -> Seen.counted(Cancellation.Queued.PARKED, key) > 0);
            // A task scheduled after the request is cleanup, which may run.
            within(
                    "the engine never recorded the task",
                    () -> handle.describe().pendingTasks() > 0);
            handle.cancel();
            try (var tasks =
                    new Serving(
                            worker(
                                    queue,
                                    Cancellation.Queued.class,
                                    Cancellation.QueuedTasks.class))) {
                within("the workflow never ended", () -> handle.status() != WorkflowStatus.RUNNING);
                if (handle.status() != WorkflowStatus.CANCELLED) {
                    throw new Failed("the workflow is " + handle.status() + ", not cancelled");
                }
                Thread.sleep(1000); // for a task that was missed to be seen running
            }
        }
        var wait = Seen.added("wait", key);
        matches(
                scenario.expect().observed(),
                object(
                        "queued_task_ran",
                        Seen.counted("queued task", key) > 0,
                        "queued_task_wait",
                        wait.isEmpty() ? null : wait.getFirst(),
                        "cleanup_ran",
                        Seen.counted("cleanup", key) > 0));
    }

    /** Starts this program as a worker for a queue. */
    private Process spawn(String queue, boolean doomed) throws IOException {
        var java = ProcessHandle.current().info().command().orElseThrow();
        var builder =
                new ProcessBuilder(
                        java,
                        "--enable-native-access=ALL-UNNAMED",
                        "-cp",
                        System.getProperty("java.class.path"),
                        Contract.class.getName(),
                        queue);
        builder.environment().put(Failures.DOOMED, doomed ? "1" : "");
        return builder.inheritIO().start();
    }

    /** Has a task take its worker's process down, and then starts another. */
    private void workerCrash(Client client, Scenario scenario)
            throws Failed, IOException, InterruptedException {
        var options = StartWorkflowOptions.taskQueue("contract-crash-" + UUID.randomUUID());
        String queue = options.taskQueue();
        Process doomed = spawn(queue, true);
        WorkflowHandle<Map<String, Object>> handle;
        try {
            handle =
                    switch (scenario.workflow()) {
                        case "crash_mid_task" ->
                                client.startWorkflow(Failures::crashMidTask, options);
                        case "task_timeout_terminal" ->
                                client.startWorkflow(Failures::taskTimeoutTerminal, options);
                        default -> throw new Failed("the harness has no " + scenario.workflow());
                    };
            if (!doomed.waitFor(RESULT_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                throw new Failed("the task did not take its worker down");
            }
        } finally {
            doomed.destroyForcibly();
        }
        if (doomed.exitValue() != Failures.DOOMED_EXIT) {
            throw new Failed("the doomed worker ended with " + doomed.exitValue());
        }
        Process survivor = spawn(queue, false);
        try {
            // An engine at its defaults takes a minute and a half to notice.
            matches(scenario.expect().result(), handle.result(RESULT_TIMEOUT.plusMinutes(2)));
        } finally {
            survivor.destroyForcibly().waitFor();
        }
    }
}
