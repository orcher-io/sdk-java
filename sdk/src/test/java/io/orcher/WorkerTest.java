package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WorkerTest {
    static class First {
        @Task(name = "twice")
        static void run(TaskContext ctx) {}
    }

    // The processor refuses this in one module. Two modules it does not see together.
    static class Second {
        @Task(name = "worker-second")
        void run(TaskContext ctx) {}
    }

    interface Elsewhere {
        @Workflow
        String away(WorkflowContext ctx);
    }

    @Test
    void aWorkerSaysAllThatIsWrong() {
        var builder = Worker.builder().definitions(First.class, Elsewhere.class);
        String wrong = assertThrows(IllegalStateException.class, builder::build).getMessage();
        assertTrue(wrong.contains("it needs a taskQueue"), wrong);
        assertTrue(
                wrong.contains("io.orcher.WorkerTest$Elsewhere defines nothing this program runs"),
                wrong);

        assertEquals(
                "maxConcurrentTasks must be at least 1, got 0",
                assertThrows(
                                IllegalArgumentException.class,
                                () -> Worker.builder().maxConcurrentTasks(0))
                        .getMessage());
    }

    @Test
    void aWorkerReportsTheReleasedVersion() {
        var worker = Worker.builder().taskQueue("q").definitions(Second.class).build();
        assertEquals("java", worker.options.getSdkName());
        assertEquals(System.getProperty("orcher.test.version"), worker.options.getSdkVersion());
    }

    @Test
    void aWorkerPollsUnlessToldToStream() {
        var builder = Worker.builder().taskQueue("q").definitions(Second.class);
        assertEquals("TRANSPORT_POLL", builder.build().options.getTransport().name());
        builder.transport(Transport.STREAM);
        assertEquals("TRANSPORT_STREAM", builder.build().options.getTransport().name());
    }

    @Test
    void aTaskOnAnObjectNeedsTheObject() {
        var worker = Worker.builder().taskQueue("q").definitions(Second.class).build();
        String missing = assertThrows(IllegalStateException.class, worker::run).getMessage();
        assertTrue(missing.contains("give the worker one with registerTaskInstance"), missing);

        assertThrows(IllegalArgumentException.class, () -> worker.registerTaskInstance("text"));
        worker.registerTaskInstance(new Second());
        assertThrows(IllegalStateException.class, () -> worker.registerTaskInstance(new Second()));
    }

    @Actor(name = "worker-needs")
    static class Needs {
        Needs(String database) {}

        @Operation
        void work(ActorContext ctx) {}
    }

    @Test
    void anActorNeedsItsObject() {
        var worker = Worker.builder().taskQueue("q").definitions(Needs.class).build();
        String missing = assertThrows(IllegalStateException.class, worker::run).getMessage();
        assertTrue(missing.contains("WorkerTest$Needs with registerActorInstance"), missing);

        assertThrows(IllegalArgumentException.class, () -> worker.registerActorInstance("text"));
        worker.registerActorInstance(new Needs("there"));
        assertThrows(
                IllegalStateException.class, () -> worker.registerActorInstance(new Needs("")));
    }

    @Test
    void retryPolicies() {
        var policy = RetryPolicy.maxAttempts(5).backoffCoefficient(3);
        assertEquals(5, policy.maxAttempts());
        assertEquals(1, policy.initialInterval().toSeconds());
        assertThrows(IllegalArgumentException.class, () -> RetryPolicy.maxAttempts(0));
        assertThrows(IllegalArgumentException.class, () -> policy.backoffCoefficient(0.5));
    }
}
