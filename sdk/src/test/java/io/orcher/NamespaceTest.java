package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class NamespaceTest {
    @Test
    void retentionIsChecked() {
        var options = UpdateNamespaceOptions.defaults();
        assertEquals(
                "retentionDays must be at least 0, got -1",
                assertThrows(IllegalArgumentException.class, () -> options.retentionDays(-1))
                        .getMessage());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ORCHER_TEST_SERVER", matches = ".+")
    void aNamespaceOnAnEngine() {
        String name = "java-" + UUID.randomUUID();
        try (var client = Client.connect(System.getenv("ORCHER_TEST_SERVER"))) {
            assertThrows(IllegalArgumentException.class, () -> client.createNamespace(name, -1));
            assertThrows(IllegalArgumentException.class, () -> client.listNamespaces(0, 0));
            assertThrows(IllegalArgumentException.class, () -> client.listNamespaces(1, -1));

            var created =
                    client.createNamespace(
                            name, 7, CreateNamespaceOptions.defaults().description("for a test"));
            assertEquals(name, created.name());
            assertEquals("for a test", created.description());
            assertEquals(7, created.retentionDays());
            assertTrue(created.createdAt().isPresent());
            assertThrows(ClientException.class, () -> client.createNamespace(name, 7));

            var changed =
                    client.updateNamespace(
                            name,
                            UpdateNamespaceOptions.defaults()
                                    .retentionDays(30)
                                    .ownerEmail("ada@example.com"));
            assertEquals(30, changed.retentionDays());
            assertEquals("ada@example.com", changed.ownerEmail());
            assertEquals("for a test", changed.description());

            var reset =
                    client.updateNamespace(
                            name, UpdateNamespaceOptions.defaults().retentionDays(0));
            assertEquals(0, reset.retentionDays());
            assertEquals("ada@example.com", reset.ownerEmail());
            String unset = name + "-unset";
            assertEquals(0, client.createNamespace(unset, 0).retentionDays());
            client.deleteNamespace(unset);

            assertEquals("active", client.getNamespace(name).status());
            assertEquals(1, client.listNamespaces(1, 0).size());
            client.deprecateNamespace(name);
            assertEquals("deprecated", client.getNamespace(name).status());
            client.deleteNamespace(name);
            assertThrows(ClientException.class, () -> client.getNamespace("java-missing"));
        }
    }
}
