package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.orcher.internal.proto.client.IdReusePolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StartWorkflowOptionsTest {
    private final StartWorkflowOptions options = StartWorkflowOptions.taskQueue("orders");

    @Test
    void withoutAReusePolicyTheEngineChooses() {
        assertEquals(
                IdReusePolicy.ID_REUSE_POLICY_UNSPECIFIED,
                options.workflowId("order-1").idReusePolicy());
    }

    @ParameterizedTest
    @EnumSource(WorkflowIdReusePolicy.class)
    void aReusePolicyIsSentAsItWasSet(WorkflowIdReusePolicy policy) {
        assertEquals(
                "ID_REUSE_POLICY_" + policy,
                options.workflowIdReusePolicy(policy).workflowId("order-1").idReusePolicy().name());
    }
}
