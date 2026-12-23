package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SagaTest {
    private final List<String> undone = new ArrayList<>();

    private Action undo(String name, Exception failure) {
        return () -> {
            undone.add(name);
            if (failure != null) {
                throw failure;
            }
        };
    }

    private static String broken() {
        throw new IllegalStateException("broken");
    }

    @Test
    void aFailedStepUndoesTheOnesBefore() {
        var saga = new Saga();
        assertEquals(
                "done", saga.addStep(() -> "done").withCompensation(undo("a", null)).execute());
        saga.addStep(() -> undone.size()).execute();
        saga.addCompensation(null, undo("c", null));
        var step = saga.addStep(SagaTest::broken).withCompensation(undo("d", null));
        assertEquals(
                "broken", assertThrows(IllegalStateException.class, step::execute).getMessage());
        assertEquals(List.of("c", "a"), undone);
        assertTrue(saga.isCompleted());
        assertEquals(0, saga.compensate(), "only once");
    }

    @Test
    void aCompensationThatFailsStopsNoOther() {
        var saga = new Saga();
        saga.addCompensation("first", undo("first", null));
        saga.addCompensation(null, undo("second", new WorkflowCanceledException()));
        saga.addCompensation("third", undo("third", new IOException("declined")));
        var failed =
                assertThrows(
                        SagaCompensationException.class, saga.addStep(SagaTest::broken)::execute);
        assertEquals(List.of("third", "step_2"), failed.failed());
        assertEquals(3, undone.size());
        assertEquals("broken", failed.stepFailure().getMessage());
        assertSame(failed.reason(), failed.getSuppressed()[0]);
        assertNull(failed.getCause(), "it passes for none of its exceptions");
        assertEquals(
                "saga: 2 compensations failed, the first of them \"third\": declined; they ran"
                        + " because a step failed: broken",
                failed.getMessage());
    }

    @Test
    void aCommittedSagaUndoesNothing() {
        var saga = new Saga();
        saga.addCompensation("never", undo("never", null));
        saga.commit();
        assertEquals(0, saga.compensate());
        assertEquals(List.of(), undone);
    }
}
