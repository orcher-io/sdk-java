package io.orcher.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.orcher.testing.TestTaskContext;
import io.orcher.testing.TestWorkflowEnvironment;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrdersTest {
    private static final Orders.Order ORDER = new Orders.Order("42", "ada@example.com");

    @Test
    void theReceiptIsSent() {
        var env = new TestWorkflowEnvironment();
        env.mockTask(Orders::charge).returns("receipt-1");
        var sent = env.mockTask(Orders::sendReceipt).returns(null);

        assertEquals("receipt-1", env.executeWorkflow(Orders::checkout, ORDER));
        assertEquals(List.of("receipt-1"), sent.calls());
    }

    @Test
    void aCharge() {
        assertEquals("receipt-42", Orders.charge(TestTaskContext.create(), ORDER));
    }
}
