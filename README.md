# ORCHER Java SDK

Crash-proof workflows, written as plain Java.

> [!IMPORTANT]
> This SDK is being built and has no release yet. Workflows, tasks, events,
> child workflows, queries, updates, sagas, actors, sessions and streams work.
> The test environment, plugins and encryption come next.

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

### Events, queries and updates

A workflow waits for events, and answers questions from its own variables. An
interface names what it answers, so the compiler checks both sides:

```java
interface Approval {
    @Query
    String status(WorkflowContext ctx);
}

@Workflow
static boolean approve(WorkflowContext ctx, String document) {
    String[] status = {"waiting"};
    ctx.registerQueryHandler(Approval::status, () -> status[0]);
    var answer = ctx.waitForEventWithTimeout("answer", Boolean.class, Duration.ofDays(3));
    status[0] = answer.isPresent() ? "answered" : "expired";
    return answer.orElse(false);
}
```

A client calls `handle.sendEvent("answer", true)` and
`handle.query(Approval::status)`. An `@Update` is called the same way with
`handle.update`, and may change the workflow's variables.

### Child workflows and restarts

`ctx.executeChildWorkflow(Orders::checkout, order).await()` runs another
workflow and returns its result. `ctx.startChildWorkflow` returns a handle to
send it events or to cancel it. `throw ctx.restartFresh(input)` starts the
workflow again with a new history, for one that runs for long.

### Actors

An actor keeps state under a key. Its operations take turns, except those that
only read:

```java
@Actor
static class Cart {
    @Operation
    int add(ActorContext ctx, String item) {
        return ctx.state().update("count", Integer.class, 0, n -> n + 1);
    }

    @Operation(mode = Operation.Mode.SHARED)
    int count(SharedActorContext ctx) {
        return ctx.state().get("count", Integer.class).orElse(0);
    }
}

static int shop(Client client) {
    return client.actor(Cart.class, "user-42").invoke(Cart::add, "tea");
}
```

The worker makes the `Cart` itself. Give it one whose constructor takes
something with `worker.registerActorInstance(new Cart(database))`.

### Sessions and streams

A session keeps a series of tasks on one worker, for what is only on that
machine. A task writes to a stream while it runs, and a client reads along:

```java
@Task
static String download(TaskContext ctx, String url) {
    ctx.stream("progress").write("started");
    return "/tmp/video";
}

@Workflow
static String fetch(WorkflowContext ctx, String url) {
    try (var session = ctx.createSession()) {
        return session.executeTask(Videos::download, url).await();
    }
}

static void follow(WorkflowHandle<String> handle) {
    for (StreamChunk chunk : handle.stream("progress")) {
        System.out.println(chunk.value(String.class));
    }
}
```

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
