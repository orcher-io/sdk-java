# ORCHER Java SDK

Crash-proof workflows, written as plain Java.

It needs Java 21 or later. The SDK runs on the same Rust core as the other
ORCHER SDKs: the core does the networking, polling and replay, and Java runs
your workflows and tasks.

Questions or ideas? Chat with us on [Discord](https://discord.gg/38gKYBUqjZ).

## Install

<!-- x-release-please-start-version -->

With Gradle:

```kotlin
dependencies {
    implementation("io.orcher:orcher-sdk:0.2.1")
    annotationProcessor("io.orcher:orcher-processor:0.2.1")
    testImplementation("io.orcher:orcher-testing:0.2.1")
}
```

With Maven:

```xml
<dependencies>
  <dependency>
    <groupId>io.orcher</groupId>
    <artifactId>orcher-sdk</artifactId>
    <version>0.2.1</version>
  </dependency>
  <dependency>
    <groupId>io.orcher</groupId>
    <artifactId>orcher-testing</artifactId>
    <version>0.2.1</version>
    <scope>test</scope>
  </dependency>
</dependencies>
<build>
  <plugins>
    <plugin>
      <artifactId>maven-compiler-plugin</artifactId>
      <configuration>
        <release>21</release>
        <annotationProcessorPaths>
          <path>
            <groupId>io.orcher</groupId>
            <artifactId>orcher-processor</artifactId>
            <version>0.2.1</version>
          </path>
        </annotationProcessorPaths>
      </configuration>
    </plugin>
  </plugins>
</build>
```

<!-- x-release-please-end -->

The annotation processor finds your workflows and tasks, so a worker runs them
without a list.

[UPGRADING.md](UPGRADING.md) says what changes from one release to the next.

Every package is signed. If you check signatures, this is the fingerprint of
the release key:

```text
6ED2 B599 7F77 4CD3 10CD  E063 722C E242 AF36 6774
```

## Workflows and tasks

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
        Worker.builder().taskQueue("orders").build().run();
    }
}
```

A worker runs every `@Workflow` and `@Task` in the program, with no list to
keep. An annotation processor finds them when the program compiles, and refuses
what could not run. Another program starts one by its method, and the compiler
checks the input and the result:

```java
try (var client = Client.builder().build()) {
    var handle =
            client.startWorkflow(
                    Orders::checkout,
                    new Orders.Order("42", "ada@example.com"),
                    StartWorkflowOptions.taskQueue("orders"));
    String receipt = handle.result();
}
```

Both use the engine at `http://localhost:50051`. To point them at another one,
set these in the environment, or give the same settings in code, which wins:

| Variable | Default |
| --- | --- |
| `ORCHER_SERVER_URL` | `http://localhost:50051` |
| `ORCHER_NAMESPACE` | `default` |
| `ORCHER_API_KEY` | none |
| `ORCHER_MAX_LIVE_RUNS`, for workers | `0` |
| `ORCHER_VERSION_ID`, for workers | none |

To send no key while `ORCHER_API_KEY` is set, call `noApiKey()` on the builder.

A task that needs an object, such as a database, is a method of that object:
give it to the worker with `worker.registerTaskInstance(new Payments(database))`.

The client also manages namespaces: `client.createNamespace("payments", 30)`
makes one that keeps the history of finished workflows for 30 days.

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

An update can be given an id, with `UpdateOptions.defaults().updateId("raise-1")`.
A second call under the same id joins the update while it still waits for its
answer. After that, asking again under the id can run the handler again.

### Child workflows and restarts

`ctx.executeChildWorkflow(Orders::checkout, order).await()` runs another
workflow and returns its result. `ctx.startChildWorkflow` returns a handle to
send it events or to cancel it. `throw ctx.restartFresh(input)` starts the
workflow again with a new history, for one that runs for long.

`ctx.time()` is a clock that a replay repeats: `now()`, when the run started
with `startedAt()`, and how long it has run with `elapsed()`.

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

### Tests

`io.orcher:orcher-testing` runs workflows in memory, on a clock of its own, so
one that sleeps for a week takes no time to test. Tasks are given answers:

```java
@Test
void theReceiptIsSent() {
    var env = new TestWorkflowEnvironment();
    env.mockTask(Orders::charge).returns("receipt-1");
    var sent = env.mockTask(Orders::sendReceipt).returns(null);

    assertEquals("receipt-1", env.executeWorkflow(Orders::checkout, order));
    assertEquals(List.of("receipt-1"), sent.calls());
}
```

`env.startWorkflow` returns a handle, to send events, ask queries and move the
clock before the workflow ends. Workflow code that is not deterministic fails
its test. A task is a method, so a test calls it with a `TestTaskContext`, and
`TestActor.of(new Cart(), "user-42")` keeps an actor's state in memory.

### Encryption

```java
var encryption = Encryption.withKey(key).keyId("2026-12");
var client = Client.builder().encryption(encryption).build();
var worker = Worker.builder().encryption(encryption).taskQueue("orders").build();
```

Values are encrypted with AES-256-GCM before they leave the program, and the
engine never has the key. `compression(Compression.GZIP)` makes them smaller.

Values that are not encrypted are still read, so that you can turn encryption on
while workflows run. Once everything is encrypted, add `.rejectUnencrypted()` to
refuse them.

### Plugins and interceptors

An `Interceptor` wraps everything a worker runs, for tracing or access checks. A
`Plugin` brings tasks and interceptors of its own, with their settings:

```java
Worker.builder().plugin(new Models(apiKey)).interceptor(new Timing()).taskQueue("orders").build();
```

`LoggingInterceptor` comes with the SDK. It logs when each workflow, task attempt
and actor operation starts and ends, and how long it took. Inputs and results are
left out unless you add `.logInput()` or `.logOutput()`:

```java
Worker.builder().interceptor(LoggingInterceptor.create()).taskQueue("orders").build();
```

`io.orcher:orcher-opentelemetry` traces and measures the same with
OpenTelemetry. Both interceptors use the program's own `GlobalOpenTelemetry`,
unless you give them another with `.openTelemetry(...)`:

```java
Worker.builder()
        .interceptor(TracingInterceptor.create())
        .interceptor(MetricsInterceptor.create())
        .taskQueue("orders")
        .build();
```

Every run is one trace, whichever workers did the work. For the workflow's span
to be the parent of those of its tasks, set
`.setIdGenerator(RunIdGenerator.create())` on your `SdkTracerProvider`. Without
it, as with the OpenTelemetry Java agent, they are in the same trace side by
side.

Workflow ids, run ids, actor keys and the text of errors reach your logs and
traces unencrypted, also when the worker encrypts its values. Keep personal data
out of them.

### Calls to the engine

`worker.wireMetrics()` tells how the worker's calls to the engine are going:
calls, errors, retries and latency for each method, and the work it ran. Every
count only grows, and the last ones stay after the worker has stopped:

```java
worker.wireMetrics()
        .ifPresent(
                metrics ->
                        metrics.methods()
                                .forEach((method, stats) -> System.out.println(method + " " + stats)));
```

### The core library

The SDK brings the core library for Linux, macOS and Windows, as one package for
each platform. To make a program smaller, exclude those it doesn't run on, such
as `io.orcher:orcher-native-windows-x86_64`. It is unpacked to Java's temporary
folder, and on Windows to `%LOCALAPPDATA%\orcher\core`, where it stays. Where
nothing can be written, set `ORCHER_CORE_LIBRARY` to a copy.

Java 24 and later warn when a library loads native code. Start Java with
`--enable-native-access=ALL-UNNAMED` to allow it.

The library's warnings go to the logger `io.orcher.Core`, through Java's
`System.Logger` as everything the SDK logs. At `DEBUG` it also tells what its
pollers do. The level is read once, when the first worker or client starts.

A program that is a Java module needs `requires io.orcher.sdk;` and
`requires tools.jackson.databind;`.

## Example

[`examples`](examples) is a small program with its tests. Its workflow runs with
`./gradlew :examples:run` once an engine runs.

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

`packaging-test` is a program that uses the packages as a user would:

```sh
scripts/native.sh # gets the core library from sdk-core's release (needs gh)
./gradlew publishAllPublicationsToStagingRepository
./gradlew -p packaging-test test
```

These variables turn on more tests:

| Variable | What it does |
| --- | --- |
| `ORCHER_TEST_JAVA` | The `java` to test on, when not the one that runs Gradle. |
| `ORCHER_VERIFY` | sdk-core's `orcher-verify`. Replays its recorded runs. |
| `ORCHER_TEST_SERVER` | An engine's URL. Runs a worker and a client against it. |
| `ORCHER_CORE_LIBRARY` | The ORCHER core library, which the engine tests need. |

[`contract`](contract) runs the scenarios that every ORCHER SDK shares against an
engine.
