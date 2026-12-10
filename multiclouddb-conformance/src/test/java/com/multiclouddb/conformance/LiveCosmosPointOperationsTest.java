// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import com.multiclouddb.api.MulticloudDbClient;
import com.multiclouddb.api.MulticloudDbClientConfig;
import com.multiclouddb.api.MulticloudDbClientFactory;
import com.multiclouddb.api.ProviderId;
import com.multiclouddb.api.ResourceAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs the shared point-operation contracts on the pre-created Cosmos fixture. */
final class LiveCosmosPointOperationsTest extends PointCrudConformanceTests {
    @Override
    protected MulticloudDbClient createClient() {
        assertEquals("AzureCliCredential", System.getenv("AZURE_TOKEN_CREDENTIALS"),
                "Live point operations require the pipeline's Azure CLI credential.");
        assertNull(System.getProperty("cosmos.key"), "The live profile must not inherit the emulator key.");
        assertNull(System.getenv("COSMOS_KEY"), "The live profile must not inherit a Cosmos key.");
        String endpoint = System.getProperty("cosmos.endpoint", "");
        assertTrue(endpoint.matches("(?i)https://[a-z0-9][a-z0-9-]*\\.documents\\.azure\\.(com|us|cn)(:443)?/?"),
                "An HTTPS live Cosmos account endpoint is required.");
        return MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .connection("endpoint", endpoint)
                .build());
    }

    @Override
    protected ResourceAddress getAddress() {
        return new ResourceAddress("multiclouddb-live-ci", "sentinel");
    }
}
