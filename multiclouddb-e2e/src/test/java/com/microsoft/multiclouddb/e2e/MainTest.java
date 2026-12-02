// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.multiclouddb.e2e;

import com.multiclouddb.api.Capability;
import com.multiclouddb.api.CapabilitySet;
import com.multiclouddb.api.DocumentResult;
import com.multiclouddb.api.MulticloudDbClient;
import com.multiclouddb.api.MulticloudDbKey;
import com.multiclouddb.api.ResourceAddress;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MainTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("database", "products");
    private static final MulticloudDbKey KEY = MulticloudDbKey.of("prod-005", "prod-005");
    private static final DocumentResult STALE = new DocumentResult(Map.of(
            "name", "USB-C Hub", "category", "electronics", "price", 59.99, "inStock", false));
    private static final DocumentResult CURRENT = new DocumentResult(Map.of(
            "name", "USB-C Hub", "category", "electronics", "price", 54.99, "inStock", true));
    private final MulticloudDbClient client = mock(MulticloudDbClient.class);
    private final RuntimeException verified = new RuntimeException("Stopped after update verification");

    @BeforeEach
    void setUp() {
        when(client.capabilities()).thenReturn(new CapabilitySet(List.of(Capability.PARTIAL_UPDATE_CAP)));
        when(client.read(ADDRESS, MulticloudDbKey.of("prod-001", "prod-001"))).thenReturn(CURRENT);
        when(client.query(any(), any())).thenReturn(null).thenThrow(verified);
    }

    @Test
    void staleAndMissingReadsConvergeWithoutRepeatingUpdate() {
        when(client.read(ADDRESS, KEY)).thenReturn(STALE, null, CURRENT);
        assertSame(verified, assertThrows(RuntimeException.class, () -> new Main(client, ADDRESS).run(null)));
        verify(client, times(3)).read(ADDRESS, KEY);
        verify(client).update(ADDRESS, KEY, Map.of("price", 54.99, "inStock", true));
    }

    @Test
    void nonConvergingReadFailsWithinBoundWithLastObservedState() {
        when(client.read(ADDRESS, KEY)).thenReturn(STALE);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            var failure = assertThrows(AssertionError.class, () -> new Main(client, ADDRESS).run(null));
            assertTrue(failure.getMessage().contains("last read:"));
            assertTrue(failure.getMessage().contains("59.99"));
        });
        verify(client).update(ADDRESS, KEY, Map.of("price", 54.99, "inStock", true));
    }

    @Test
    void interruptedPollingRestoresInterruptFlagAndDoesNotRepeatUpdate() {
        when(client.read(ADDRESS, KEY)).thenReturn(STALE);
        try {
            Thread.currentThread().interrupt();
            var failure = assertThrows(IllegalStateException.class, () -> new Main(client, ADDRESS).run(null));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
            verify(client).update(ADDRESS, KEY, Map.of("price", 54.99, "inStock", true));
        } finally {
            Thread.interrupted();
        }
    }
}
