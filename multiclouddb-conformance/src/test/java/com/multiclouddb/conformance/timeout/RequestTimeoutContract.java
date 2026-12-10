// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance.timeout;

import com.multiclouddb.api.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise native request timeouts against a delayed local transport, not an SDK wall-clock limit. */
abstract class RequestTimeoutContract {
    static final ResourceAddress ADDRESS = new ResourceAddress("db", "items");
    static final MulticloudDbKey KEY = MulticloudDbKey.of("tenant", "id");
    static final Map<String, Object> DOC = Map.of("name", "value");
    static final QueryRequest PAGE = QueryRequest.builder().partitionKey("tenant").maxPageSize(1).build();
    static final OperationOptions SHORT = OperationOptions.withTimeout(Duration.ofMillis(25));
    static final OperationOptions LONG = OperationOptions.withTimeout(Duration.ofSeconds(8));

    volatile int delayMillis;
    abstract MulticloudDbClient open(OperationOptions defaults) throws Exception;

    @ParameterizedTest
    @ValueSource(strings = {"read", "query"})
    void overrideAffectsOnlyThisCallAndAnUnsetClientKeepsNativeDefaults(String operation) throws Exception {
        try (var client = open(LONG)) {
            invoke(client, operation, OperationOptions.defaults());
            delayMillis = 250;
            nativeTimeout(() -> invoke(client, operation, SHORT));
            assertNotNull(invoke(client, operation, OperationOptions.defaults()).result());
        }
        try (var client = open(OperationOptions.defaults())) {
            assertNotNull(invoke(client, operation, OperationOptions.defaults()).result());
        }
    }

    @Test
    void writesUseTheConfiguredTimeoutUnlessOverridden() throws Exception {
        try (var client = open(SHORT)) {
            delayMillis = 250;
            client.create(ADDRESS, KEY, DOC, LONG);
            nativeTimeout(() -> client.create(ADDRESS, KEY, DOC));
            nativeTimeout(() -> client.upsert(ADDRESS, KEY, DOC));
            nativeTimeout(() -> client.update(ADDRESS, KEY, DOC));
            nativeTimeout(() -> client.delete(ADDRESS, KEY));
        }
    }

    private static OperationResponse<?> invoke(MulticloudDbClient client, String operation, OperationOptions options) {
        return operation.equals("read") ? client.read(ADDRESS, KEY, options) : client.query(ADDRESS, PAGE, options);
    }

    private static void nativeTimeout(Executable action) {
        var ex = assertThrows(MulticloudDbException.class, action);
        assertEquals(MulticloudDbErrorCategory.TIMEOUT, ex.error().category());
        assertNotNull(ex.getCause());
        assertEquals(OperationOutcome.FAILURE, ex.diagnostics().outcome());
    }
}
