package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class WorkflowStatusTest {
    @Test
    void namesEveryStatusOfTheProtocol() {
        for (var wire : io.orcher.internal.proto.client.WorkflowStatus.values()) {
            switch (wire) {
                case WORKFLOW_STATUS_UNSPECIFIED, UNRECOGNIZED ->
                        assertEquals(WorkflowStatus.UNKNOWN, WorkflowStatus.of(wire));
                default -> assertEquals(wire, WorkflowStatus.of(wire).wire());
            }
        }
    }
}
