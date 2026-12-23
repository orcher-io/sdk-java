package io.orcher.examples;

import io.orcher.Client;
import io.orcher.StartWorkflowOptions;
import io.orcher.Task;
import io.orcher.TaskContext;
import io.orcher.Worker;
import io.orcher.Workflow;
import io.orcher.WorkflowContext;
import java.time.Duration;

/**
 * Charges for an order and sends its receipt later.
 *
 * <p>Start an engine, then run it: {@code ./gradlew :examples:run}. It starts a worker and one
 * workflow, and prints the receipt.
 */
public final class Orders {
    private static final String QUEUE = "orders";

    record Order(String id, String email) {}

    private Orders() {}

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
        ctx.sleep(Duration.ofSeconds(10));
        ctx.executeTask(Orders::sendReceipt, receipt).await();
        return receipt;
    }

    public static void main(String[] args) {
        var worker = Worker.builder().taskQueue(QUEUE).build();
        Thread.ofPlatform().name("worker").start(worker::run);
        try (var client = Client.connect("http://localhost:50051")) {
            var handle =
                    client.startWorkflow(
                            Orders::checkout,
                            new Order("42", "ada@example.com"),
                            StartWorkflowOptions.taskQueue(QUEUE));
            System.out.println("the workflow returned " + handle.result());
        } finally {
            worker.shutdown();
        }
    }
}
