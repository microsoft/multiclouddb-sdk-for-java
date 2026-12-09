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
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Tag("dynamo")
@Tag("emulator")
public class DynamoDiagnosticsTest extends DiagnosticsConformanceTest {
    @Override
    protected ProviderId providerId() {
        return ProviderId.DYNAMO;
    }

    @Test
    @Order(6)
    @DisplayName("Point CRUD preserves DynamoDB Local's HTTP status and consumed capacity")
    void pointCrudPreservesHttpStatusAndConsumedCapacity() throws Exception {
        ResourceAddress address = ConformanceHarness.defaultAddress(providerId());
        MulticloudDbKey key = ConformanceHarness.uniqueKey("diag-dynamo");
        ConformanceResources.prepare(providerId());
        try {
            assertPointDiagnostics(client.create(address, key, Map.of("value", 1)), OperationNames.CREATE);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            var read = client.read(address, key);
            while (read.result() == null && System.nanoTime() - deadline < 0) {
                Thread.sleep(100);
                read = client.read(address, key);
            }
            assertNotNull(read.result(), "The created item must become readable within five seconds");
            assertPointDiagnostics(read, OperationNames.READ);
            assertPointDiagnostics(client.update(address, key, Map.of("value", 2)), OperationNames.UPDATE);
            assertPointDiagnostics(client.upsert(address, key, Map.of("value", 3)), OperationNames.UPSERT);
            assertPointDiagnostics(client.delete(address, key), OperationNames.DELETE);
        } finally {
            client.delete(address, key);
        }
    }

    private void assertPointDiagnostics(OperationResponse<?> response, String operation) {
        assertNotNull(response, operation + " must return a response");
        OperationDiagnostics diagnostics = response.diagnostics();
        ConformanceHarness.assertDiagnostics(diagnostics, providerId(), operation, OperationOutcome.SUCCESS);
        assertEquals(200, diagnostics.statusCode(), operation + " must preserve the native HTTP status");
        assertEquals(StatusCodeDomain.HTTP, diagnostics.statusCodeDomain());
        ResourceConsumption consumption = diagnostics.consumption();
        assertNotNull(consumption, operation + " must preserve the requested consumed capacity");
        assertEquals(ResourceConsumption.Unit.DYNAMODB_CAPACITY_UNIT, consumption.unit());
        assertEquals(ResourceConsumption.Coverage.UNKNOWN, consumption.coverage());
    }
}
