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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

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
            assertEquals(budget, OperationDeadline.remaining());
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
            assertEquals(Duration.ofMillis(250), OperationDeadline.remaining());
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
    void timedWriteNeverLeavesTheWorkerHoldingCallerOwnedContainers() throws Exception {
        var time = new AtomicLong();
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS).build();
        AtomicReference<Map<String, Object>> received = new AtomicReference<>();
        when(provider.create(any(), any(), anyMap(), any())).thenAnswer(call -> {
            received.set(call.getArgument(2));
            time.set(Duration.ofSeconds(2).toNanos());
            return response(null);
        });
        var nested = new ArrayList<>(List.of("original"));
        var input = Map.<String, Object>of("nested", Map.of("list", nested), "sameList", nested);
        try (var timed = new DefaultMulticloudDbClient(provider, config, Clock.systemUTC(), time::get)) {
            var error = assertThrows(MulticloudDbException.class, () -> timed.create(ADDRESS, KEY, input,
                    OperationOptions.withTimeout(Duration.ofSeconds(1))));
            assertEquals(MulticloudDbErrorCategory.TIMEOUT, error.error().category());
            nested.clear();
            assertEquals(Map.of("nested", Map.of("list", List.of("original")), "sameList", List.of("original")),
                    received.get());
        }
    }

    private static <T> OperationResponse<T> response(T result) {
        return new OperationResponse<>(result, OperationDiagnostics.builder(ProviderId.DYNAMO, "test").build());
    }
}
