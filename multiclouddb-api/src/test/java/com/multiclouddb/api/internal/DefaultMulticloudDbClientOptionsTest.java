// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api.internal;

import com.multiclouddb.api.*;
import com.multiclouddb.api.changefeed.ChangeFeedCursor;
import com.multiclouddb.api.changefeed.ChangeFeedPage;
import com.multiclouddb.api.query.ExpressionTranslator;
import com.multiclouddb.api.query.TranslatedQuery;
import com.multiclouddb.spi.MulticloudDbProviderClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static com.multiclouddb.api.TestOperationOptions.MERGE_OPTIONS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DefaultMulticloudDbClientOptionsTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("db", "items");
    private static final MulticloudDbKey KEY = MulticloudDbKey.of("key");
    private static final Map<String, Object> DOC = Map.of("name", "value");
    private static final Duration BASE_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration OTHER_TIMEOUT = Duration.ofSeconds(5);

    private final MulticloudDbProviderClient provider = mock(MulticloudDbProviderClient.class);
    private final DefaultMulticloudDbClient client = new DefaultMulticloudDbClient(provider,
            MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS)
                    .defaultOptions(OperationOptions.builder().timeout(BASE_TIMEOUT)
                            .ttlSeconds(60).includeMetadata(true).build()).build(), MERGE_OPTIONS);
    private final ArgumentCaptor<OperationOptions> options = ArgumentCaptor.forClass(OperationOptions.class);

    @Test
    void optionsMergingIsNotPartOfThePublicApi() {
        assertThrows(NoSuchMethodException.class,
                () -> OperationOptions.class.getMethod("withDefaults", OperationOptions.class));
    }

    @Test
    void readInheritsUntouchedFieldsAndHonorsExplicitFalseForOneCallOnly() {
        when(provider.read(any(), any(), any())).thenReturn(response(null));
        client.read(ADDRESS, KEY, OperationOptions.withTimeout(OTHER_TIMEOUT));
        client.read(ADDRESS, KEY, OperationOptions.builder().includeMetadata(false).build());
        client.read(ADDRESS, KEY);
        client.read(ADDRESS, KEY, OperationOptions.defaults());
        client.read(ADDRESS, KEY, OperationOptions.builder().build());

        verify(provider, times(5)).read(eq(ADDRESS), eq(KEY), options.capture());
        var calls = options.getAllValues();
        assertOptions(calls.get(0), OTHER_TIMEOUT, null, true);
        assertOptions(calls.get(1), BASE_TIMEOUT, null, false);
        calls.subList(2, 5).forEach(call -> assertOptions(call, BASE_TIMEOUT, null, true));
    }

    @Test
    void onlyCreateAndUpsertInheritItemTtlAndPartialUpdateStillRejectsExplicitTtl() {
        when(provider.create(any(), any(), any(), any())).thenReturn(response(null));
        when(provider.upsert(any(), any(), any(), any())).thenReturn(response(null));
        when(provider.update(any(), any(), any(), any())).thenReturn(response(null));
        when(provider.capabilities()).thenReturn(new CapabilitySet(List.of(Capability.PARTIAL_UPDATE_CAP)));
        var explicitTtl = OperationOptions.builder().ttlSeconds(10).build();

        client.create(ADDRESS, KEY, DOC);
        client.upsert(ADDRESS, KEY, DOC, OperationOptions.withTimeout(OTHER_TIMEOUT));
        client.upsert(ADDRESS, KEY, DOC, explicitTtl);
        client.update(ADDRESS, KEY, DOC);
        var error = assertThrows(MulticloudDbException.class, () -> client.update(ADDRESS, KEY, DOC, explicitTtl));
        assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, error.error().category());
        assertEquals("partial_update_ttl_option", error.error().providerDetails().get("reason"));

        verify(provider, times(2)).upsert(eq(ADDRESS), eq(KEY), eq(DOC), options.capture());
        assertOptions(options.getAllValues().get(0), OTHER_TIMEOUT, 60, true);
        assertOptions(options.getValue(), BASE_TIMEOUT, 10, true);
        verify(provider).create(eq(ADDRESS), eq(KEY), eq(DOC), options.capture());
        assertOptions(options.getValue(), BASE_TIMEOUT, 60, true);
        verify(provider).update(eq(ADDRESS), eq(KEY), eq(DOC), options.capture());
        assertOptions(options.getValue(), BASE_TIMEOUT, null, true);
    }

    @Test
    void deleteQueryAndChangeFeedReceiveDefaultsWithoutInheritingTtl() {
        var cursor = ChangeFeedCursor.now();
        var query = QueryRequest.builder().nativeExpression("SELECT * FROM items").build();
        var portable = QueryRequest.builder().expression("price = @p").parameter("p", 1).build();
        var translated = TranslatedQuery.withNamedParameters("SELECT * FROM items", "", Map.of());
        var translator = mock(ExpressionTranslator.class);
        when(translator.translate(any(), any(), any())).thenReturn(translated);
        client.setExpressionTranslator(translator);
        when(provider.capabilities()).thenReturn(new CapabilitySet(List.of(
                Capability.CHANGE_FEED_CAP, Capability.PORTABLE_QUERY_EXPRESSION_CAP)));
        when(provider.delete(any(), any(), any())).thenReturn(response(null));
        var page = response(new QueryPage(List.of(), null));
        when(provider.query(any(), any(), any())).thenReturn(page);
        when(provider.queryWithTranslation(any(), any(), any(), any())).thenReturn(page);
        when(provider.readChanges(any(), any(), any())).thenReturn(new ChangeFeedPage(List.of(), cursor, false, false));

        client.delete(ADDRESS, KEY);
        client.query(ADDRESS, query);
        client.query(ADDRESS, portable);
        client.readChanges(ADDRESS, cursor);
        verify(provider).delete(eq(ADDRESS), eq(KEY), options.capture());
        verify(provider).query(eq(ADDRESS), eq(query), options.capture());
        verify(provider).queryWithTranslation(eq(ADDRESS), eq(translated), eq(portable), options.capture());
        verify(provider).readChanges(eq(ADDRESS), eq(cursor), options.capture());
        options.getAllValues().forEach(call -> assertOptions(call, BASE_TIMEOUT, null, true));
    }

    @Test
    void explicitNullOptionsFailBeforeProviderAccess() {
        var query = QueryRequest.builder().build();
        for (var call : List.<Executable>of(
                () -> client.create(ADDRESS, KEY, DOC, null),
                () -> client.read(ADDRESS, KEY, null),
                () -> client.update(ADDRESS, KEY, DOC, null),
                () -> client.upsert(ADDRESS, KEY, DOC, null),
                () -> client.delete(ADDRESS, KEY, null),
                () -> client.query(ADDRESS, query, null),
                () -> client.readChanges(ADDRESS, ChangeFeedCursor.now(), null))) {
            var error = assertThrows(NullPointerException.class, call);
            assertTrue(error.getMessage().contains("omit the options argument"), error::getMessage);
        }
        verifyNoInteractions(provider);
    }

    private static <T> OperationResponse<T> response(T result) {
        return new OperationResponse<>(result, OperationDiagnostics.builder(ProviderId.COSMOS, "test").build());
    }

    private static void assertOptions(OperationOptions actual, Duration timeout, Integer ttl, boolean metadata) {
        assertEquals(timeout, actual.timeout());
        assertEquals(ttl, actual.ttlSeconds());
        assertEquals(metadata, actual.includeMetadata());
    }
}
