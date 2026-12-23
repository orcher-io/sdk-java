package io.orcher.processor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Compiles small programs with the processor. */
class OrcherProcessorTest {
    @TempDir Path out;

    private record Source(String name, String text) {}

    /** The errors and warnings of compiling these. */
    private List<String> compile(boolean modules, Source... sources) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var found = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(found, Locale.ROOT, null)) {
            files.setLocationFromPaths(StandardLocation.CLASS_OUTPUT, List.of(out));
            var units = new ArrayList<JavaFileObject>();
            for (Source source : sources) {
                units.add(
                        new SimpleJavaFileObject(
                                URI.create("string:///" + source.name + ".java"),
                                JavaFileObject.Kind.SOURCE) {
                            @Override
                            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                                return source.text;
                            }
                        });
            }
            var options =
                    List.of(
                            "-Xlint:all,-processing,-path,-requires-automatic",
                            modules ? "--module-path" : "-classpath",
                            System.getProperty("java.class.path"));
            var task = compiler.getTask(new StringWriter(), files, found, options, null, units);
            task.setProcessors(List.of(new OrcherProcessor()));
            task.call();
        }
        return found.getDiagnostics().stream()
                .filter(d -> d.getKind() != Diagnostic.Kind.NOTE)
                .map(d -> d.getMessage(Locale.ROOT))
                .toList();
    }

    /** The errors of a class with this in it. */
    private List<String> compile(String body) throws IOException {
        return compile(
                false,
                new Source(
                        "shop/Orders",
                        """
                        package shop;
                        import io.orcher.*;
                        import java.util.*;
                        class Orders {
                        """
                                + body
                                + "\n}"));
    }

    private void refused(String body, String why) throws IOException {
        List<String> errors = compile(body);
        assertEquals(1, errors.size(), () -> body + "\n" + errors);
        assertTrue(errors.get(0).contains(why), () -> body + "\n" + errors);
        assertFalse(
                Files.exists(out.resolve("META-INF/services/io.orcher.Definitions")),
                "nothing is registered");
    }

    @Test
    void writesWhatAClassDefines() throws IOException {
        List<String> problems =
                compile(
                        """
                            record Order(String id) {}
                            @Task(name = "a \\"quoted\\" \\n é", timeout = "90s", priority = 3,
                                    retryPolicy = @Retry(maxAttempts = RetryPolicy.UNLIMITED,
                                            initialInterval = "250ms",
                                            nonRetryableErrorTypes = {"Declined", "Lost"}))
                            static List<? extends Order> all(TaskContext ctx, Map<String, int[]> in) {
                                return List.of();
                            }
                            @Task void onObject(TaskContext ctx, long n) throws Exception {}
                            @Workflow static void nothing(WorkflowContext ctx) {
                                ctx.executeTask(Orders::all, Map.of()).await().get(0).id();
                                ctx.executeTask(Orders::onObject, 1L).priority(1).await();
                                ctx.executeTask(Payments::charge, new Order("1")).await();
                                ctx.executeTask(Orders::alone).await();
                            }
                            @Deprecated @Task static int alone(TaskContext ctx) { return 1; }
                            interface Payments {
                                @Task String charge(TaskContext ctx, Order order);
                                @Workflow void refund(WorkflowContext ctx, Order order);
                            }
                            static class Cards implements Payments {
                                @Task public String charge(TaskContext ctx, Order order) {
                                    return "";
                                }
                                public void refund(WorkflowContext ctx, Order order) {}
                            }
                        """);
        assertEquals(List.of(), problems, "it compiles without a warning");
        assertEquals(
                List.of(
                        "shop.OrdersDefinitions",
                        "shop.Orders_CardsDefinitions",
                        "shop.Orders_PaymentsDefinitions"),
                Files.readAllLines(out.resolve("META-INF/services/io.orcher.Definitions")));
        String written = Files.readString(out.resolve("shop/OrdersDefinitions.java"));
        assertTrue(written.contains("\"a \\\"quoted\\\" \\012 \\u00e9\""), written);
        assertTrue(
                written.contains(".retry(-1, 250L, 60000L, 2.0, \"Declined\", \"Lost\")"), written);
        assertTrue(written.contains(".timeout(90000L)"), written);
        assertTrue(
                written.contains("new io.orcher.TypeOf<java.util.Map<java.lang.String, int[]>>"));
    }

    @Test
    void refusesWhatCannotRun() throws IOException {
        refused("@Workflow String x(WorkflowContext ctx) { return null; }", "must be static");
        refused("@Task static void x() {}", "takes a TaskContext and at most one input");
        refused(
                "@Task static void x(WorkflowContext ctx) {}",
                "takes a TaskContext and at most one input");
        refused(
                "@Workflow static void x(WorkflowContext ctx, int a, int b) {}",
                "Put several values in a record");
        refused("@Task private static void x(TaskContext ctx) {}", "can't be private");
        refused("@Task static <T> void x(TaskContext ctx, T in) {}", "can't have type parameters");
        refused(
                "@Task static void x(TaskContext ctx) {} static void x(int n) {}",
                "can't be overloaded");
        refused(
                "@Task(name = \"a\") static void x(TaskContext ctx) {}"
                        + " @Task(name = \"a\") static void y(TaskContext ctx) {}",
                "\"a\" is already the name of shop.Orders.x");
        refused(
                "private static class In { @Task static void x(TaskContext ctx) {} }",
                "In can't be private");
        refused(
                "private record In() {} @Task static void x(TaskContext ctx, In in) {}",
                "In can't be private");
        refused("@Task(name = \" \") static void x(TaskContext ctx) {}", "the name is empty");
        refused("@Task(retry = 0) static void x(TaskContext ctx) {}", "at least once");
        refused("@Task(timeout = \"5\") static void x(TaskContext ctx) {}", "\"30s\"");
        refused("@Task(timeout = \"0s\") static void x(TaskContext ctx) {}", "above zero");
        refused(
                "@Task(retry = 1, retryPolicy = @Retry) static void x(TaskContext ctx) {}",
                "not both");
        refused("@Task(priority = -1) static void x(TaskContext ctx) {}", "0 or more");
    }

    @Test
    void actorsQueriesAndUpdates() throws IOException {
        assertEquals(
                List.of(),
                compile(
                        """
                            @Query static List<String> all(WorkflowContext ctx, int n) {
                                return List.of();
                            }
                            @Update static void change(WorkflowContext ctx) {}
                            interface Own { @Query int size(WorkflowContext ctx); }
                            @Actor(name = "cart") static class Cart {
                                @Operation int add(ActorContext ctx, String item) { return 1; }
                                @Operation(name = "see", mode = Operation.Mode.SHARED)
                                void look(SharedActorContext ctx) {}
                            }
                            @Actor static class Needs {
                                Needs(String database) {}
                                @Operation void work(ActorContext ctx) {}
                            }
                            @Actor interface Elsewhere {
                                @Operation long count(ActorContext ctx, long by);
                            }
                            static void use(WorkflowHandle<Void> handle, Client client) {
                                String first = handle.query(Orders::all, 1).get(0);
                                handle.update(Orders::change);
                                int size = handle.query(Own::size);
                                var cart = client.actor(Cart.class, "k");
                                int n = cart.invoke(Cart::add, "tea");
                                cart.invoke(Cart::look);
                                long m = client.actor(Elsewhere.class, "k")
                                        .invoke(Elsewhere::count, 2L);
                            }
                        """));
        String cart = Files.readString(out.resolve("shop/Orders_CartDefinitions.java"));
        assertTrue(
                cart.contains(
                        "registry.actor(\"cart\", shop.Orders.Cart.class, shop.Orders.Cart::new)"));
        assertTrue(cart.contains(".operation(\"see\", \"look\", true,"), cart);
        String needs = Files.readString(out.resolve("shop/Orders_NeedsDefinitions.java"));
        assertTrue(needs.contains("\"Needs\", shop.Orders.Needs.class, null)"), needs);
        assertFalse(
                compile(
                                """
                                @Actor static class A { @Operation void a(ActorContext ctx) {} }
                                @Actor static class B { @Operation void b(ActorContext ctx) {} }
                                static void use(Client client) {
                                    client.actor(A.class, "k").invoke(B::b);
                                }
                                """)
                        .isEmpty(),
                "another actor's operation");
    }

    @Test
    void refusesActorsAndQueriesThatCannotRun() throws IOException {
        refused("@Query static void x(WorkflowContext ctx) {}", "returns the answer");
        refused("@Update int x(WorkflowContext ctx) { return 1; }", "register a handler");
        refused(
                "@Query @Update static int x(WorkflowContext ctx) { return 1; }",
                "can't be both @Query and @Update");
        refused("@Operation void x(ActorContext ctx) {}", "belongs in a class marked @Actor");
        refused("@Actor static class A {}", "has no @Operation method");
        refused(
                "@Actor abstract static class A { @Operation void x(ActorContext ctx) {} }",
                "not abstract");
        refused(
                "@Actor static class A { @Operation static void x(ActorContext ctx) {} }",
                "is an instance method");
        refused(
                "@Actor static class A { @Operation void x(SharedActorContext ctx) {} }",
                "is marked @Operation(mode = Operation.Mode.SHARED)");
        refused(
                "@Actor static class A { @Operation(mode = Operation.Mode.SHARED)"
                        + " void x(ActorContext ctx) {} }",
                "a shared @Operation method takes a SharedActorContext");
        refused(
                "@Actor static class A { @Operation void x(ActorContext ctx) {}"
                        + " @Operation(name = \"x\") void y(ActorContext ctx) {} }",
                "another operation \"x\"");
        refused(
                "@Actor(name = \"a\") static class A { @Operation void x(ActorContext ctx) {} }"
                        + " @Actor(name = \"a\") static class B {"
                        + " @Operation void x(ActorContext ctx) {} }",
                "\"a\" is already the name of shop.Orders.A");
    }

    @Test
    void aCallOfTheWrongTypeDoesNotCompile() throws IOException {
        String task = "@Task static int size(TaskContext ctx, String in) { return 1; }";
        for (String call :
                List.of(
                        "ctx.executeTask(Orders::size, 1).await();",
                        "String s = ctx.executeTask(Orders::size, \"a\").await();",
                        "ctx.executeTask(Orders::sise, \"a\").await();",
                        "ctx.executeTask(Orders::size).await();")) {
            List<String> errors =
                    compile(task + "@Workflow static void w(WorkflowContext ctx) {" + call + "}");
            assertFalse(errors.isEmpty(), call);
        }
    }

    @Test
    void aNamedModuleSaysWhatItProvides() throws IOException {
        var orders =
                new Source(
                        "shop/Orders",
                        "package shop; import io.orcher.*;"
                                + " public class Orders { @Task static void x(TaskContext c) {} }");
        String module = "module shop { requires io.orcher.sdk; %s }";
        List<String> errors =
                compile(true, new Source("module-info", module.formatted("")), orders);
        assertEquals(1, errors.size(), errors::toString);
        assertTrue(
                errors.get(0)
                        .contains("provides io.orcher.Definitions with shop.OrdersDefinitions;"),
                errors::toString);
        assertEquals(
                List.of(),
                compile(
                        true,
                        new Source(
                                "module-info",
                                module.formatted(
                                        "provides io.orcher.Definitions with"
                                                + " shop.OrdersDefinitions;")),
                        orders));
    }
}
