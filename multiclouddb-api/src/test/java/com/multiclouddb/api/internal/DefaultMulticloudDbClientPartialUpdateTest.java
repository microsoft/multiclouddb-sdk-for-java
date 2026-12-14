// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api.internal;

import com.multiclouddb.api.*;
import com.multiclouddb.spi.MulticloudDbProviderClient;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.multiclouddb.api.TestOperationOptions.MERGE_OPTIONS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DefaultMulticloudDbClientPartialUpdateTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("db", "items");
    private static final MulticloudDbKey KEY = MulticloudDbKey.of("tenant", "item");

    @Test
    void invalidUpdatesFailBeforeCapabilityLookupOrProviderDelegation() throws Exception {
        List<Map<String, Object>> invalid = new ArrayList<>();
        invalid.add(null);
        invalid.add(Map.of());
        var eleven = new LinkedHashMap<String, Object>();
        for (int i = 0; i < 11; i++) eleven.put("f" + i, i);
        invalid.add(eleven);
        for (String name : List.of("", " \t", "ID", "PartitionKey", "SORTKEY", "ttl",
                "ttlExpiry", "data", "_custom", "x".repeat(50_001), "\u00e9".repeat(25_001))) {
            invalid.add(Map.of(name, "value"));
        }
        var nullName = new LinkedHashMap<String, Object>();
        nullName.put(null, "value");
        invalid.add(nullName);
        invalid.add(Map.of("value", new Object()));
        invalid.add(Map.of("value", 9_007_199_254_740_992L));
        var cycle = new LinkedHashMap<String, Object>();
        cycle.put("self", cycle);
        invalid.add(cycle);
        Object deep = "leaf";
        for (int i = 0; i < 33; i++) deep = List.of(deep);
        invalid.add(Map.of("deep", deep));
        for (ProviderId provider : List.of(ProviderId.COSMOS, ProviderId.DYNAMO, ProviderId.SPANNER)) {
            var boundary = mock(MulticloudDbProviderClient.class);
            try (var client = client(boundary, provider)) {
                for (var fields : invalid) {
                    var error = assertThrows(MulticloudDbException.class,
                            () -> client.update(ADDRESS, KEY, fields));
                    assertError(error, MulticloudDbErrorCategory.INVALID_REQUEST);
                }
                assertError(assertThrows(MulticloudDbException.class,
                                () -> client.update(ADDRESS, KEY, Map.of("name", "value"),
                                        OperationOptions.builder().ttlSeconds(120).build())),
                        MulticloudDbErrorCategory.INVALID_REQUEST);
                var error = assertThrows(MulticloudDbException.class,
                        () -> client.update(ADDRESS, KEY, eleven));
                assertEquals("partial_update_field_count_limit", error.error().providerDetails().get("reason"));
                assertEquals("11", error.error().providerDetails().get("actualFields"));
                assertEquals("10", error.error().providerDetails().get("maximumFields"));
                verifyNoInteractions(boundary);
            }
        }
    }

    @Test
    void delegatesNeutralValuesUnchangedWithoutAJsonSizeGate() throws Exception {
        var boundary = mock(MulticloudDbProviderClient.class);
        when(boundary.capabilities()).thenReturn(new CapabilitySet(List.of(Capability.PARTIAL_UPDATE_CAP)));
        try (var client = client(boundary, ProviderId.DYNAMO)) {
            var fields = new LinkedHashMap<String, Object>();
            fields.put(".", Map.of("child", "value"));
            fields.put("/", List.of(1, "two"));
            fields.put("~", null);
            fields.put(" customer ", Map.of());
            fields.put("large", "x".repeat(408_577));
            fields.put("\u00e9".repeat(25_000), true);
            for (int i = 6; i < 10; i++) fields.put("f" + i, i);
            var metadata = OperationDiagnostics.builder(ProviderId.DYNAMO, "update").requestId("native-id").build();
            when(boundary.update(eq(ADDRESS), eq(KEY), same(fields), same(OperationOptions.defaults())))
                    .thenReturn(new OperationResponse<>(null, metadata));
            var response = client.update(ADDRESS, KEY, fields);
            verify(boundary).update(eq(ADDRESS), eq(KEY), same(fields), same(OperationOptions.defaults()));
            assertNull(response.result());
            assertEquals(OperationOutcome.SUCCESS, response.diagnostics().outcome());
            assertEquals("native-id", response.diagnostics().requestId());
            assertNull(fields.get("~"));
            assertEquals(10, fields.size());
            assertEquals(408_577, ((String) fields.get("large")).length());
        }
    }

    @Test
    void missingOrUnsupportedCapabilityNeverDelegatesToLegacyUpdate() throws Exception {
        for (CapabilitySet caps : List.of(new CapabilitySet(List.of()),
                new CapabilitySet(List.of(Capability.PARTIAL_UPDATE_UNSUPPORTED)))) {
            var boundary = mock(MulticloudDbProviderClient.class);
            when(boundary.capabilities()).thenReturn(caps);
            try (var client = client(boundary, ProviderId.SPANNER)) {
                var error = assertThrows(MulticloudDbException.class,
                        () -> client.update(ADDRESS, KEY, Map.of("field", 1)));
                assertError(error, MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY);
                assertEquals(Capability.PARTIAL_UPDATE, error.error().providerDetails().get("capability"));
                verify(boundary).capabilities();
                verifyNoMoreInteractions(boundary);
            }
        }
    }

    @Test
    void closedClientWinsAndReadQueryResultsAreNotFiltered() throws Exception {
        var boundary = mock(MulticloudDbProviderClient.class);
        try (var client = client(boundary, ProviderId.DYNAMO)) {
            var legacy = Map.<String, Object>of("id", "user-id", "ttl", 42, "_custom", "keep",
                    "data", List.of("value"), "sortKey", "legacy");
            var result = new DocumentResult(new LinkedHashMap<>(legacy));
            var request = QueryRequest.builder().build();
            var page = new QueryPage(List.of(legacy), null);
            when(boundary.read(eq(ADDRESS), eq(KEY), any())).thenReturn(new OperationResponse<>(result,
                    OperationDiagnostics.builder(ProviderId.DYNAMO, "read").build()));
            when(boundary.query(eq(ADDRESS), same(request), any())).thenReturn(new OperationResponse<>(page,
                    OperationDiagnostics.builder(ProviderId.DYNAMO, "query").build()));
            assertSame(result, client.read(ADDRESS, KEY).result());
            assertSame(page.items(), client.query(ADDRESS, request).result().items());
            assertEquals(legacy, result.document());
            client.close();
            clearInvocations(boundary);
            assertError(assertThrows(MulticloudDbException.class,
                    () -> client.update(ADDRESS, KEY, null)), MulticloudDbErrorCategory.CLIENT_CLOSED);
            verifyNoInteractions(boundary);
        }
    }

    private static DefaultMulticloudDbClient client(MulticloudDbProviderClient boundary, ProviderId provider) {
        return new DefaultMulticloudDbClient(boundary,
                MulticloudDbClientConfig.builder().provider(provider).build(), MERGE_OPTIONS);
    }

    private static void assertError(MulticloudDbException error, MulticloudDbErrorCategory category) {
        assertEquals(category, error.error().category());
        assertEquals("update", error.error().operation());
        assertFalse(error.error().retryable());
        assertNotNull(error.diagnostics());
        assertEquals("update", error.diagnostics().operation());
        assertEquals(OperationOutcome.FAILURE, error.diagnostics().outcome());
    }
}
