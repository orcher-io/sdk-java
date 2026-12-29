package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Looks at workflows on the engine at ORCHER_TEST_SERVER. */
@EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
@Timeout(60)
class VisibilityEngineTest {
    private static final Duration LIMIT = Duration.ofSeconds(30);

    @Workflow(name = "engine-idles")
    static String idles(WorkflowContext ctx) {
        ctx.sleep(Duration.ofMillis(300));
        return ctx.waitForEvent("go", String.class);
    }

    @Test
    void describesListsAndResets() throws Exception {
        String server = System.getenv("ORCHER_TEST_SERVER");
        String queue = "java-" + UUID.randomUUID();
        var worker =
                Worker.builder()
                        .serverUrl(server)
                        .taskQueue(queue)
                        .definitions(VisibilityEngineTest.class)
                        .build();
        Thread running = Thread.ofVirtual().start(worker::run);
        try (var client = Client.connect(server)) {
            var ids = new ArrayList<String>();
            WorkflowHandle<String> last = null;
            for (int i = 0; i < 3; i++) {
                last =
                        client.startWorkflow(
                                VisibilityEngineTest::idles, StartWorkflowOptions.taskQueue(queue));
                ids.addFirst(last.workflowId());
            }
            describes(last, queue);
            assertEquals(ids, listed(client, queue, WorkflowStatus.RUNNING));

            last.sendEvent("go", "went");
            assertEquals("went", last.result(LIMIT));
            var ended = last.describe();
            assertEquals(WorkflowStatus.COMPLETED, ended.status());
            assertTrue(ended.closeTime().isPresent());

            String run = last.reset(2, "to try again");
            assertNotEquals("", run);
            assertNotEquals(last.runId(), run);
            var before = last.forRun(last.runId());
            assertEquals(WorkflowStatus.RESET, before.status());
            assertEquals(WorkflowStatus.RESET, before.describe().status());
            assertEquals(List.of(last.workflowId()), listed(client, queue, WorkflowStatus.RESET));
            assertEquals(List.of(), listed(client, queue, WorkflowStatus.UNKNOWN));
            var again = last.forRun(run);
            again.sendEvent("go", "went again");
            assertFalse(again.result(LIMIT).isEmpty());

            var found =
                    client.searchWorkflows(
                            "workflow_type = \"engine-idles\"",
                            SearchWorkflowsOptions.defaults().pageSize(1));
            assertTrue(found.workflows().size() <= 1);
            var missing = client.getWorkflowHandle(String.class, "missing-" + queue);
            assertEquals(
                    ErrorCode.WORKFLOW_NOT_FOUND,
                    assertThrows(WorkflowException.class, missing::describe).code());
        } finally {
            worker.shutdown();
            running.join();
        }
    }

    private static void describes(WorkflowHandle<String> handle, String queue) throws Exception {
        var described = handle.describe();
        while (described.startTime().isEmpty()) { // it is, until a worker has it
            Thread.sleep(10);
            described = handle.describe();
        }
        assertEquals(handle.workflowId(), described.workflowId());
        assertEquals(handle.runId(), described.runId());
        assertEquals("engine-idles", described.workflowType());
        assertEquals(queue, described.taskQueue());
        assertEquals(WorkflowStatus.RUNNING, described.status());
        assertEquals(Optional.empty(), described.closeTime());
        var ago = Duration.between(described.startTime().orElseThrow(), Instant.now()).abs();
        assertTrue(ago.compareTo(Duration.ofMinutes(1)) < 0, ago.toString());
    }

    /** Two of a page, then the last. */
    private static List<String> listed(Client client, String queue, WorkflowStatus status) {
        var options =
                ListWorkflowsOptions.defaults()
                        .taskQueue(queue)
                        .workflowType("engine-idles")
                        .status(status)
                        .order(ListOrder.START_TIME_DESCENDING)
                        .pageSize(2);
        var listed = new ArrayList<String>();
        var page = client.listWorkflows(options);
        page.workflows().forEach(w -> listed.add(w.workflowId()));
        while (page.hasNextPage()) {
            page = client.listWorkflows(options.pageToken(page.nextPageToken()));
            page.workflows().forEach(w -> listed.add(w.workflowId()));
        }
        return listed;
    }
}
