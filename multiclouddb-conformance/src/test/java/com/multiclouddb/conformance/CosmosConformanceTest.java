// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import com.multiclouddb.api.*;
import org.junit.jupiter.api.Tag;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Cosmos DB conformance test running against the Cosmos DB Emulator.
 * <p>
 * Prerequisites:
 * <ul>
 * <li>Cosmos DB Emulator running on https://localhost:8081</li>
 * <li>Database "todoapp" and container "todos" (partition key: /partitionKey) must
 * exist</li>
 * </ul>
 * <p>
 * To skip when emulator is unavailable, run with:
 * {@code -DskipCosmosTests=true}
 */
@Tag("cosmos")
@Tag("emulator")
class CosmosConformanceTest extends CrudConformanceTests {

    private static final String ENDPOINT = System.getProperty(
            "cosmos.endpoint", "https://localhost:8081");
    private static final String KEY = System.getProperty(
            "cosmos.key",
            "C2y6yDjf5/R+ob0N8A7Cgv30VRDJIWEHLM+4QDU5DE2nQ9nDuVTqobD4b8mGGyPMbIZnqyMsEcaGQy67XIw/Jw==");
    private static final String DATABASE = System.getProperty(
            "cosmos.database", "todoapp");
    private static final String CONTAINER = System.getProperty(
            "cosmos.container", "todos");

    @Override
    protected MulticloudDbClientConfig.Builder clientConfig() {
        return MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .connection("endpoint", ENDPOINT)
                .connection("key", KEY);
    }

    @Override
    protected void assertStoredTtl(DocumentResult item, Integer seconds, long writeStart, long writeEnd) {
        if (seconds == null) {
            assertFalse(item.document().containsKey("ttl"), "Partial update must not add an item TTL");
        } else {
            var stored = assertInstanceOf(Number.class, item.document().get("ttl"));
            assertEquals(seconds.doubleValue(), stored.doubleValue());
        }
    }

    @Override
    protected ResourceAddress getAddress() {
        return new ResourceAddress(DATABASE, CONTAINER);
    }
}
