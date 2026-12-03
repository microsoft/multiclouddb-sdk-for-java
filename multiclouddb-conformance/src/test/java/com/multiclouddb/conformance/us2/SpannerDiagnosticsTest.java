// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance.us2;

import com.multiclouddb.api.*;
import com.multiclouddb.conformance.ConformanceHarness;
import com.multiclouddb.conformance.SpannerTestSchema;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.*;

@Tag("spanner")
@Tag("emulator")
public class SpannerDiagnosticsTest extends DiagnosticsConformanceTest {
    @BeforeAll
    static void ensureSchema() throws ExecutionException, InterruptedException {
        ResourceAddress address = ConformanceHarness.defaultAddress(ProviderId.SPANNER);
        SpannerTestSchema.ensureSchema(address.database(), address.collection());
    }

    @Override
    protected ProviderId providerId() {
        return ProviderId.SPANNER;
    }

    @Test
    @Order(6)
    @DisplayName("Point CRUD preserves common diagnostics without inventing Spanner status or consumption")
    void pointCrudRetainsUnavailableNativeDiagnostics() {
        ResourceAddress address = ConformanceHarness.defaultAddress(providerId());
        MulticloudDbKey key = ConformanceHarness.uniqueKey("diag-spanner");
        client.ensureDatabase(address.database());
        client.ensureContainer(address);
        try {
            assertPointDiagnostics(client.create(address, key, Map.of("value", 1)), OperationNames.CREATE);
            var read = client.read(address, key);
            assertPointDiagnostics(read, OperationNames.READ);
            assertNotNull(read.result(), "The created document must be readable");
            var failure = assertThrows(MulticloudDbException.class,
                    () -> client.update(address, key, Map.of("value", 2)));
            assertEquals(MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY, failure.error().category());
            ConformanceHarness.assertDiagnostics(failure.diagnostics(), providerId(), OperationNames.UPDATE,
                    OperationOutcome.FAILURE);
            assertNull(failure.diagnostics().statusCode());
            assertNull(failure.diagnostics().statusCodeDomain());
            assertNull(failure.diagnostics().consumption());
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
        assertNull(diagnostics.statusCode(), "The Spanner adapter does not synthesize a native success status");
        assertNull(diagnostics.statusCodeDomain());
        assertNull(diagnostics.consumption(), "Spanner does not expose per-operation billable consumption");
        assertEquals(0, diagnostics.requestCharge());
    }
}
