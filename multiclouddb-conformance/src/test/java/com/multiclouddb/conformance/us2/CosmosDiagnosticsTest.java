// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance.us2;

import com.multiclouddb.api.*;
import com.multiclouddb.conformance.ConformanceHarness;
import com.multiclouddb.conformance.ConformanceResources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@Tag("cosmos")
@Tag("emulator")
public class CosmosDiagnosticsTest extends DiagnosticsConformanceTest {
    @Override
    protected ProviderId providerId() {
        return ProviderId.COSMOS;
    }

    @Test
    @Order(6)
    @DisplayName("Point CRUD preserves the emulator's HTTP status and request units")
    void pointCrudPreservesHttpStatusAndRequestUnits() throws Exception {
        ResourceAddress address = ConformanceHarness.defaultAddress(providerId());
        MulticloudDbKey key = ConformanceHarness.uniqueKey("diag-cosmos");
        ConformanceResources.prepare(providerId());
        try {
            assertPointDiagnostics(client.create(address, key, Map.of("value", 1)),
                    OperationNames.CREATE, 201);
            var read = client.read(address, key);
            assertPointDiagnostics(read, OperationNames.READ, 200);
            assertNotNull(read.result(), "The created document must be readable");
            assertPointDiagnostics(client.update(address, key, Map.of("value", 2)),
                    OperationNames.UPDATE, 200);
            assertPointDiagnostics(client.upsert(address, key, Map.of("value", 3)),
                    OperationNames.UPSERT, 200);
            assertPointDiagnostics(client.delete(address, key), OperationNames.DELETE, 204);
        } finally {
            client.delete(address, key);
        }
    }

    private void assertPointDiagnostics(OperationResponse<?> response, String operation, int status) {
        assertNotNull(response, operation + " must return a response");
        OperationDiagnostics diagnostics = response.diagnostics();
        ConformanceHarness.assertDiagnostics(diagnostics, providerId(), operation, OperationOutcome.SUCCESS);
        assertEquals(status, diagnostics.statusCode(), operation + " must preserve the native HTTP status");
        assertEquals(StatusCodeDomain.HTTP, diagnostics.statusCodeDomain());
        ResourceConsumption consumption = diagnostics.consumption();
        assertNotNull(consumption, operation + " must preserve the emulator's request charge");
        assertEquals(ResourceConsumption.Unit.COSMOS_REQUEST_UNIT, consumption.unit());
        assertEquals(ResourceConsumption.Coverage.UNKNOWN, consumption.coverage());
    }
}
