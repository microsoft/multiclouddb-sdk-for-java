// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opt-in live Entra smoke test against an administrator-provisioned fixture.
 * The live-cosmos profile selects this test; ordinary builds exclude it.
 */
public final class LiveCosmosEntraAuthenticationTest {
    @Test
    void entraAuthenticationPerformsCreateReadDelete() throws Exception {
        assertEquals("AzureCliCredential", java.lang.System.getenv("AZURE_TOKEN_CREDENTIALS"),
                "The live test requires the pipeline's Azure CLI credential.");
        assertTrue(java.lang.System.getProperty("cosmos.endpoint", "").matches(
                "(?i)https://[a-z0-9][a-z0-9-]*\\.documents\\.azure\\.(com|us|cn)(:443)?/?"),
                "An HTTPS live Cosmos account endpoint is required.");
        assertNull(java.lang.System.getProperty("cosmos.key"),
                "The live profile must not inherit the emulator key.");

        com.multiclouddb.api.MulticloudDbClientConfig config =
                com.multiclouddb.api.MulticloudDbClientConfig.builder()
                        .provider(com.multiclouddb.api.ProviderId.COSMOS)
                        .connection("endpoint", java.lang.System.getProperty("cosmos.endpoint"))
                        .build();
        var key = com.multiclouddb.api.MulticloudDbKey.of("entra-live-" + java.util.UUID.randomUUID());
        var address = new com.multiclouddb.api.ResourceAddress("multiclouddb-live-ci", "sentinel");
        try (com.multiclouddb.api.MulticloudDbClient client =
                com.multiclouddb.api.MulticloudDbClientFactory.create(config)) {
            try (java.lang.AutoCloseable cleanup = () -> client.delete(address, key)) {
                client.create(address, key, Map.of("probe", key.partitionKey()));
                var result = client.read(address, key);
                assertNotNull(result.result());
                assertEquals(key.partitionKey(), result.result().document().get("probe"),
                        "The read must return this run's document.");
            }
        }
    }
}
