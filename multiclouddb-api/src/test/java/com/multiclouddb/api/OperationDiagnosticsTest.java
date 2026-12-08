// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class OperationDiagnosticsTest {

    @Test
    void toStringIncludesPortableFieldsAndMasksSessionToken() {
        var start = Instant.parse("2026-01-01T00:00:00Z");
        var end = start.plusMillis(50);
        var diagnostics = OperationDiagnostics.builder(ProviderId.COSMOS, OperationNames.READ)
                .startTime(start).endTime(end).duration(Duration.ofMillis(50))
                .outcome(OperationOutcome.NOT_FOUND)
                .statusCode(404).statusCodeDomain(StatusCodeDomain.HTTP)
                .consumption(new ResourceConsumption(2.5, ResourceConsumption.Unit.COSMOS_REQUEST_UNIT,
                        ResourceConsumption.Coverage.UNKNOWN))
                .sessionToken("private-session-token")
                .build();

        String text = diagnostics.toString();
        assertTrue(text.contains("startTime=2026-01-01T00:00:00Z"));
        assertTrue(text.contains("endTime=2026-01-01T00:00:00.050Z"));
        assertTrue(text.contains("duration=PT0.05S"));
        assertTrue(text.contains("outcome=NOT_FOUND"));
        assertTrue(text.contains("statusCode=404"));
        assertTrue(text.contains("statusCodeDomain=HTTP"));
        assertTrue(text.contains("requestCharge=2.5"));
        assertTrue(text.contains("consumption={amount=2.5, unit=COSMOS_REQUEST_UNIT, coverage=UNKNOWN}"));
        assertTrue(text.contains("sessionToken=<present>"));
        assertFalse(text.contains("private-session-token"));
    }

    @Test
    void toStringDistinguishesUnavailableFieldsFromMeasuredZero() {
        var diagnostics = new OperationDiagnostics(null, null, null, "legacy-request");
        String unavailable = diagnostics.toString();
        assertTrue(unavailable.contains("provider=null"));
        assertTrue(unavailable.contains("startTime=null"));
        assertTrue(unavailable.contains("endTime=null"));
        assertTrue(unavailable.contains("outcome=null"));
        assertTrue(unavailable.contains("statusCodeDomain=null"));
        assertTrue(unavailable.contains("consumption=null"));
        assertTrue(unavailable.contains("sessionToken=null"));
        assertTrue(unavailable.contains("requestCharge=0.0"));

        String measured = diagnostics.toBuilder()
                .consumption(new ResourceConsumption(0, ResourceConsumption.Unit.DYNAMODB_CAPACITY_UNIT,
                        ResourceConsumption.Coverage.PARTIAL))
                .build().toString();
        assertTrue(measured.contains(
                "consumption={amount=0.0, unit=DYNAMODB_CAPACITY_UNIT, coverage=PARTIAL}"));
        assertFalse(measured.contains("consumption=null"));
    }

    @Test
    void consumptionDistinguishesUnavailableFromZeroAndCopiesWithoutLosingUnits() {
        var legacy = OperationDiagnostics.builder(ProviderId.DYNAMO, "read", Duration.ZERO)
                .requestCharge(2).build();
        assertNull(legacy.consumption());
        var zero = new ResourceConsumption(0, ResourceConsumption.Unit.DYNAMODB_CAPACITY_UNIT,
                ResourceConsumption.Coverage.UNKNOWN);
        var measured = legacy.toBuilder().consumption(zero).build();
        assertSame(zero, measured.toBuilder().build().consumption());
        assertEquals(0, measured.requestCharge());
        assertEquals(2, legacy.requestCharge());
        assertNull(OperationDiagnostics.builder(ProviderId.SPANNER, "read").build().duration());
    }

    @Test
    void consumptionRejectsInvalidAmounts() {
        for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> new ResourceConsumption(invalid,
                    ResourceConsumption.Unit.COSMOS_REQUEST_UNIT, ResourceConsumption.Coverage.UNKNOWN));
        }
    }

    @Test
    void copyingLegacyMetadataAllowsWrapperToSupplyMissingIdentityAndTiming() {
        var legacy = new OperationDiagnostics(null, null, null, "legacy-request");
        var completed = legacy.toBuilder().provider(ProviderId.COSMOS).operation("read")
                .duration(Duration.ofMillis(1)).build();
        assertEquals("legacy-request", completed.requestId());
        assertEquals(ProviderId.COSMOS, completed.provider());
        assertEquals("read", completed.operation());
        assertNull(legacy.duration());
    }

    @Test
    void builder_requiredFields_areMandatory() {
        assertThrows(NullPointerException.class,
                () -> OperationDiagnostics.builder(null, "read", Duration.ZERO));
        assertThrows(NullPointerException.class,
                () -> OperationDiagnostics.builder(ProviderId.COSMOS, null, Duration.ZERO));
        assertThrows(NullPointerException.class,
                () -> OperationDiagnostics.builder(ProviderId.COSMOS, "read", null));
    }

    @Test
    void builder_optionalFields_defaultToNullOrZero() {
        OperationDiagnostics diag = OperationDiagnostics
                .builder(ProviderId.COSMOS, OperationNames.READ, Duration.ofMillis(50))
                .build();

        assertEquals(ProviderId.COSMOS, diag.provider());
        assertEquals(OperationNames.READ, diag.operation());
        assertEquals(Duration.ofMillis(50), diag.duration());
        assertNull(diag.requestId());
        assertNull(diag.statusCode());
        assertEquals(0.0, diag.requestCharge(), 1e-9);
        assertNull(diag.etag());
        assertNull(diag.sessionToken());
        assertEquals(0, diag.itemCount());
    }

    @Test
    void builder_allFields_arePopulated() {
        OperationDiagnostics diag = OperationDiagnostics
                .builder(ProviderId.DYNAMO, OperationNames.QUERY, Duration.ofMillis(120))
                .requestId("req-123")
                .statusCode(200)
                .requestCharge(4.5)
                .etag("etag-abc")
                .sessionToken("session-xyz")
                .itemCount(10)
                .build();

        assertEquals(ProviderId.DYNAMO, diag.provider());
        assertEquals(OperationNames.QUERY, diag.operation());
        assertEquals(Duration.ofMillis(120), diag.duration());
        assertEquals("req-123", diag.requestId());
        assertEquals(Integer.valueOf(200), diag.statusCode());
        assertEquals(4.5, diag.requestCharge(), 1e-9);
        assertEquals("etag-abc", diag.etag());
        assertEquals("session-xyz", diag.sessionToken());
        assertEquals(10, diag.itemCount());
    }

    @Test
    void queryResponse_carriesDiagnosticsOutsidePage() {
        OperationDiagnostics diag = OperationDiagnostics
                .builder(ProviderId.COSMOS, OperationNames.QUERY, Duration.ofMillis(30))
                .requestCharge(2.0)
                .itemCount(3)
                .build();

        QueryPage page = new QueryPage(null, null);
        OperationResponse<QueryPage> response = new OperationResponse<>(page, diag);
        assertSame(page, response.result());
        assertSame(diag, response.diagnostics());
        assertEquals(2.0, response.diagnostics().requestCharge(), 1e-9);
        assertEquals(3, response.diagnostics().itemCount());
    }

    @Test
    void queryPage_withoutItems_isEmpty() {
        QueryPage page = new QueryPage(null, null);
        assertTrue(page.items().isEmpty());
        assertFalse(page.hasMore());
    }

    @Test
    void queryPage_hasMore_isTrueWhenTokenPresent() {
        QueryPage page = new QueryPage(null, "token-abc");
        assertTrue(page.hasMore());
        assertEquals("token-abc", page.continuationToken());
    }

    @Test
    void queryPage_emptyToken_normalisedToNull() {
        QueryPage page = new QueryPage(null, "");
        assertFalse(page.hasMore());
        assertNull(page.continuationToken());
    }
}
