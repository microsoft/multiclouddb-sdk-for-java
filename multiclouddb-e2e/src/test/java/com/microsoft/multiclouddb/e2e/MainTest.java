// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.multiclouddb.e2e;

import com.multiclouddb.api.Capability;
import com.multiclouddb.api.CapabilitySet;
import com.multiclouddb.api.DocumentResult;
import com.multiclouddb.api.MulticloudDbClient;
import com.multiclouddb.api.MulticloudDbKey;
import com.multiclouddb.api.OperationDiagnostics;
import com.multiclouddb.api.OperationOutcome;
import com.multiclouddb.api.OperationResponse;
import com.multiclouddb.api.ProviderId;
import com.multiclouddb.api.ResourceAddress;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MainTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("test", "products");
    private static final MulticloudDbKey KEY = MulticloudDbKey.of("prod-003", "prod-003");
    private static final MulticloudDbKey UPDATE_KEY = MulticloudDbKey.of("prod-005", "prod-005");
    private static final Map<String, Object> FIELDS = Map.of("price", 54.99, "inStock", true);
    private static final DocumentResult STALE = new DocumentResult(Map.of(
            "name", "USB-C Hub", "category", "electronics", "price", 59.99, "inStock", false));
    private static final DocumentResult CURRENT = new DocumentResult(Map.of(
            "name", "USB-C Hub", "category", "electronics", "price", 54.99, "inStock", true));
    private final MulticloudDbClient client = mock(MulticloudDbClient.class);
    private final Main main = new Main(client, ADDRESS);

    MainTest() {
        when(client.providerId()).thenReturn(ProviderId.DYNAMO);
    }

    private void stubUpdate(OperationOutcome outcome) {
        when(client.capabilities()).thenReturn(new CapabilitySet(List.of(Capability.PARTIAL_UPDATE_CAP)));
        when(client.update(ADDRESS, UPDATE_KEY, FIELDS)).thenReturn(response("update", null, outcome));
    }

    @Test
    void staleAndMissingReadsConvergeWithoutRepeatingUpdate() {
        stubUpdate(OperationOutcome.SUCCESS);
        when(client.read(ADDRESS, UPDATE_KEY))
                .thenReturn(response("read", STALE, OperationOutcome.SUCCESS))
                .thenReturn(response("read", null, OperationOutcome.NOT_FOUND))
                .thenReturn(response("read", new DocumentResult(FIELDS), OperationOutcome.SUCCESS))
                .thenReturn(response("read", CURRENT, OperationOutcome.SUCCESS));
        main.updateProductAndAwaitVisibility(Duration.ofSeconds(5));
        verify(client, times(4)).read(ADDRESS, UPDATE_KEY);
        verify(client).update(ADDRESS, UPDATE_KEY, FIELDS);
    }

    @Test
    void nonConvergingReadFailsWithinBoundWithLastObservedState() {
        stubUpdate(OperationOutcome.SUCCESS);
        when(client.read(ADDRESS, UPDATE_KEY)).thenReturn(response("read", STALE, OperationOutcome.SUCCESS));
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            var failure = assertThrows(AssertionError.class,
                    () -> main.updateProductAndAwaitVisibility(Duration.ofMillis(100)));
            assertTrue(failure.getMessage().contains("last read:"));
            assertTrue(failure.getMessage().contains("59.99"));
        });
        verify(client).update(ADDRESS, UPDATE_KEY, FIELDS);
    }

    @Test
    void interruptedPollingRestoresInterruptFlagAndDoesNotRepeatUpdate() {
        stubUpdate(OperationOutcome.SUCCESS);
        when(client.read(ADDRESS, UPDATE_KEY)).thenReturn(response("read", STALE, OperationOutcome.SUCCESS));
        try {
            Thread.currentThread().interrupt();
            var failure = assertThrows(IllegalStateException.class,
                    () -> main.updateProductAndAwaitVisibility(Duration.ofSeconds(5)));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
            verify(client).read(ADDRESS, UPDATE_KEY);
            verify(client).update(ADDRESS, UPDATE_KEY, FIELDS);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void invalidUpdateDiagnosticsFailBeforePolling() {
        stubUpdate(OperationOutcome.FAILURE);
        var error = assertThrows(AssertionError.class,
                () -> main.updateProductAndAwaitVisibility(Duration.ofSeconds(5)));
        assertTrue(error.getMessage().contains("update must provide completed common diagnostics"));
        verify(client).update(ADDRESS, UPDATE_KEY, FIELDS);
        verify(client, never()).read(ADDRESS, UPDATE_KEY);
    }

    @Test
    void deletionWaitsForStaleReadToBecomeNotFound() {
        when(client.read(ADDRESS, KEY)).thenReturn(response(true, OperationOutcome.SUCCESS))
                .thenReturn(response(false, OperationOutcome.NOT_FOUND));

        main.awaitDeletion("prod-003", Duration.ofSeconds(10));

        verify(client, times(2)).read(ADDRESS, KEY);
    }

    @Test
    void deletionFailsWhenVisibilityBudgetIsExhausted() {
        when(client.read(ADDRESS, KEY)).thenReturn(response(true, OperationOutcome.SUCCESS));

        var error = assertThrows(AssertionError.class,
                () -> main.awaitDeletion("prod-003", Duration.ZERO));

        assertTrue(error.getMessage().contains("remained visible"));
        verify(client).read(ADDRESS, KEY);
    }

    @Test
    void deletionStillChecksNotFoundDiagnostics() {
        when(client.read(ADDRESS, KEY)).thenReturn(response(false, OperationOutcome.SUCCESS));

        var error = assertThrows(AssertionError.class,
                () -> main.awaitDeletion("prod-003", Duration.ofSeconds(10)));

        assertTrue(error.getMessage().contains("completed common diagnostics"));
        verify(client).read(ADDRESS, KEY);
    }

    @Test
    void deletionDoesNotRetryReadFailures() {
        var failure = new IllegalStateException("read failed");
        when(client.read(ADDRESS, KEY)).thenThrow(failure);

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> main.awaitDeletion("prod-003", Duration.ofSeconds(10))));
        verify(client).read(ADDRESS, KEY);
    }

    @Test
    void deletionPreservesInterruptAndStopsWaiting() {
        when(client.read(ADDRESS, KEY)).thenReturn(response(true, OperationOutcome.SUCCESS));
        Thread.currentThread().interrupt();
        try {
            var error = assertThrows(AssertionError.class,
                    () -> main.awaitDeletion("prod-003", Duration.ofSeconds(10)));
            assertInstanceOf(InterruptedException.class, error.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
            verify(client).read(ADDRESS, KEY);
        } finally {
            Thread.interrupted();
        }
    }

    private static OperationResponse<DocumentResult> response(boolean found, OperationOutcome outcome) {
        return response("read", found ? new DocumentResult(Map.of("id", "prod-003")) : null, outcome);
    }

    private static <T> OperationResponse<T> response(String operation, T result, OperationOutcome outcome) {
        Instant now = Instant.now();
        var diagnostics = OperationDiagnostics.builder(ProviderId.DYNAMO, operation)
                .startTime(now).endTime(now).duration(Duration.ZERO).outcome(outcome).build();
        return new OperationResponse<>(result, diagnostics);
    }
}
