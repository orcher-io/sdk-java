# ORCHER Java SDK

Crash-proof workflows, written as plain Java.

> [!IMPORTANT]
> This SDK is being built and has no release yet. Workflows, tasks, timers,
> steps, the worker and the client work. Events, child workflows, queries,
> updates, actors, sessions and streams come next.

It needs Java 21 or later. The SDK runs on the same Rust core as the other
ORCHER SDKs: the core does the networking, polling and replay, and Java runs
your workflows and tasks.

```java
import io.orcher.*;
import java.time.Duration;

class Orders {
    record Order(String id, String email) {}

    @Task(retry = 5, timeout = "30s")
    static String charge(TaskContext ctx, Order order) {
        return "receipt-" + order.id();
    }

    @Task
    static void sendReceipt(TaskContext ctx, String receipt) {
        System.out.println("sent " + receipt);
    }

    @Workflow
    static String checkout(WorkflowContext ctx, Order order) {
        String receipt = ctx.executeTask(Orders::charge, order).priority(5).await();
        ctx.sleep(Duration.ofMinutes(10));
        ctx.executeTask(Orders::sendReceipt, receipt).await();
        return receipt;
    }

    public static void main(String[] args) {
        Worker.builder().serverUrl("http://localhost:50051").taskQueue("orders").build().run();
    }
}
```

A worker runs every `@Workflow` and `@Task` in the program, with no list to
keep. An annotation processor finds them when the program compiles, and refuses
what could not run. Another program starts one by its method, and the compiler
checks the input and the result:

```java
try (var client = Client.connect("http://localhost:50051")) {
    var handle =
            client.startWorkflow(
                    Orders::checkout,
                    new Orders.Order("42", "ada@example.com"),
                    StartWorkflowOptions.taskQueue("orders"));
    String receipt = handle.result();
}
```

A task that needs an object, such as a database, is a method of that object:
give it to the worker with `worker.registerTaskInstance(new Payments(database))`.

## Development

The tests load a small library built from `testlib`, which needs a Rust
toolchain:

```sh
cargo build --release --manifest-path testlib/Cargo.toml
./gradlew test
```

`./gradlew spotlessApply` formats the code. `./gradlew test -PsoakSeconds=600`
runs the load test for ten minutes. `scripts/protos.sh` updates the protocol's
definitions from orcher-io/protos.

These variables turn on more tests:

| Variable | What it does |
| --- | --- |
| `ORCHER_TEST_JAVA` | The `java` to test on, when not the one that runs Gradle. |
| `ORCHER_VERIFY` | sdk-core's `orcher-verify`. Replays its recorded runs. |
| `ORCHER_TEST_SERVER` | An engine's URL. Runs a worker and a client against it. |
| `ORCHER_CORE_LIBRARY` | The ORCHER core library, which the engine tests need. |
