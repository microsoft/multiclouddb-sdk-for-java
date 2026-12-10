// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import com.multiclouddb.api.DocumentResult;
import com.multiclouddb.api.MulticloudDbClient;
import com.multiclouddb.api.MulticloudDbClientConfig;
import com.multiclouddb.api.MulticloudDbClientFactory;
import com.multiclouddb.api.MulticloudDbKey;
import com.multiclouddb.api.OperationNames;
import com.multiclouddb.api.OperationOptions;
import com.multiclouddb.api.ProviderId;
import com.multiclouddb.api.ResourceAddress;
import com.multiclouddb.api.ResourceConsumption;
import com.multiclouddb.api.StatusCodeDomain;

import java.util.Map;

import static com.multiclouddb.api.OperationOutcome.SUCCESS;
import static com.multiclouddb.conformance.ConformanceHarness.assertResponse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

    @Override
    protected DocumentResult roundTripDocument(MulticloudDbKey key, Map<String, Object> document) {
        client.create(getAddress(), key, document);
        var response = client.read(getAddress(), key, OperationOptions.builder().includeMetadata(true).build());
        var result = assertResponse(response, ProviderId.COSMOS, OperationNames.READ, SUCCESS);
        assertNotNull(result, "Point read must return a document.");
        var metadata = result.metadata();
        assertNotNull(metadata, "A point read with includeMetadata must return Cosmos metadata.");
        assertTrue(metadata.version() != null && !metadata.version().isBlank(), "Missing Cosmos ETag.");
        assertNotNull(metadata.lastModified(), "Missing Cosmos write timestamp.");

        var diagnostics = response.diagnostics();
        assertEquals(200, diagnostics.statusCode(), "Point read must expose the native HTTP status.");
        assertEquals(StatusCodeDomain.HTTP, diagnostics.statusCodeDomain());
        var charge = diagnostics.consumption();
        assertNotNull(charge, "Point read must report its Cosmos request charge.");
        assertEquals(ResourceConsumption.Unit.COSMOS_REQUEST_UNIT, charge.unit());
        assertTrue(charge.amount() > 0, "Point read must consume request units.");
        return result;
    }
}
