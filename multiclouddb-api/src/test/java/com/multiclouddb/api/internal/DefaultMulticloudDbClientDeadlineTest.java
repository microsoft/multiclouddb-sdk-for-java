// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api.internal;

import com.multiclouddb.api.*;
import com.multiclouddb.api.query.ExpressionTranslator;
import com.multiclouddb.api.query.TranslatedQuery;
import com.multiclouddb.spi.MulticloudDbProviderClient;
import com.multiclouddb.spi.OperationDeadline;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.AbstractList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DefaultMulticloudDbClientDeadlineTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("db", "items");
    private static final MulticloudDbKey KEY = MulticloudDbKey.of("key");
    private final MulticloudDbProviderClient provider = mock(MulticloudDbProviderClient.class);

    @Test
    void nonpositiveTimeoutIsRejectedBeforeItCanBeUsedAsADefaultOrOverride() {
        for (var invalid : List.of(Duration.ZERO, Duration.ofNanos(-1))) {
            assertThrows(IllegalArgumentException.class, () -> OperationOptions.withTimeout(invalid));
            assertThrows(IllegalArgumentException.class, () -> OperationOptions.builder().timeout(invalid));
        }
        assertNull(OperationOptions.withTimeout(null).timeout());
        assertNull(OperationOptions.builder().timeout(null).build().timeout());
    }

    @Test
    void requestWithItsOwnTtlStillUsesTheConfiguredTimeout() throws Exception {
        var budget = Duration.ofSeconds(2);
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.DYNAMO)
                .defaultOptions(OperationOptions.withTimeout(budget)).build();
        when(provider.create(any(), any(), anyMap(), any())).thenAnswer(call -> {
            assertEquals(budget, OperationDeadline.current().remaining());
            assertEquals(120, call.<OperationOptions>getArgument(3).ttlSeconds());
            return response(null);
        });
        try (var client = new DefaultMulticloudDbClient(provider, config, Clock.systemUTC(), () -> 0L)) {
            client.create(ADDRESS, KEY, Map.of("name", "value"), OperationOptions.builder().ttlSeconds(120).build());
        }
    }

    @Test
    void translationSpendsTheSameBudgetAndEvenACompletedLatePageIsATimeout() throws Exception {
        var time = new AtomicLong();
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.DYNAMO).build();
        var query = QueryRequest.builder().expression("price = @p").parameter("p", 1).build();
        var translator = mock(ExpressionTranslator.class);
        var translated = TranslatedQuery.withNamedParameters("select price from items", "", Map.of());
        when(translator.translate(any(), any(), any())).thenAnswer(call -> {
            time.addAndGet(Duration.ofMillis(750).toNanos());
            return translated;
        });
        when(provider.capabilities()).thenReturn(new CapabilitySet(List.of(Capability.PORTABLE_QUERY_EXPRESSION_CAP)));
        when(provider.queryWithTranslation(any(), same(translated), same(query), any())).thenAnswer(call -> {
            assertEquals(Duration.ofMillis(250), OperationDeadline.current().remaining());
            time.addAndGet(Duration.ofMillis(251).toNanos());
            return response(new QueryPage(List.of(), null));
        });
        try (var timed = new DefaultMulticloudDbClient(provider, config, Clock.systemUTC(), time::get)) {
            timed.setExpressionTranslator(translator);
            var error = assertThrows(MulticloudDbException.class,
                    () -> timed.query(ADDRESS, query, OperationOptions.withTimeout(Duration.ofSeconds(1))));
            assertEquals(MulticloudDbErrorCategory.TIMEOUT, error.error().category());
            assertEquals(Duration.ofMillis(1001), error.diagnostics().duration());
        }
    }

    @Test
    void expiryDuringWriteValidationStopsIterationBeforeProviderAccess() throws Exception {
        var time = new AtomicLong();
        var timeout = Duration.ofMillis(100);
        var values = new AbstractList<Integer>() {
            public int size() { return 2; }
            public Integer get(int index) {
                assertEquals(0, index, "validation continued after the deadline");
                time.set(timeout.toNanos());
                return 1;
            }
        };
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.DYNAMO).build();
        try (var client = new DefaultMulticloudDbClient(provider, config, Clock.systemUTC(), time::get)) {
            var failure = assertThrows(MulticloudDbException.class, () -> client.create(ADDRESS, KEY,
                    Map.of("values", values), OperationOptions.withTimeout(timeout)));
            assertEquals(MulticloudDbErrorCategory.TIMEOUT, failure.error().category());
            verifyNoInteractions(provider);
        }
    }

    @Test
    void nestedUntimedCallDoesNotInheritOrClearTheCallersDeadline() throws Exception {
        var caller = Thread.currentThread();
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.DYNAMO).build();
        when(provider.read(any(), any(), any())).thenAnswer(call -> {
            assertNull(OperationDeadline.current());
            return response(null);
        });
        var client = new DefaultMulticloudDbClient(provider, config, Clock.systemUTC(), () -> 0L);
        var timeout = Duration.ofSeconds(1);
        when(provider.create(any(), any(), anyMap(), any())).thenAnswer(call -> {
            assertSame(caller, Thread.currentThread());
            client.read(ADDRESS, KEY);
            assertEquals(timeout, OperationDeadline.current().remaining());
            return response(null);
        });
        try (client) {
            client.create(ADDRESS, KEY, Map.of("name", "value"), OperationOptions.withTimeout(timeout));
            assertNull(OperationDeadline.current());
        }
    }

    private static <T> OperationResponse<T> response(T result) {
        return new OperationResponse<>(result, OperationDiagnostics.builder(ProviderId.DYNAMO, "test").build());
    }
}
