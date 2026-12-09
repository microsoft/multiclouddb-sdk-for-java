// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.cosmos;

import com.azure.cosmos.CosmosAsyncClient;
import com.azure.cosmos.CosmosAsyncContainer;
import com.azure.cosmos.CosmosAsyncDatabase;
import com.azure.cosmos.CosmosClientBuilder;
import com.azure.cosmos.CosmosException;
import com.azure.cosmos.models.CosmosContainerProperties;
import com.azure.cosmos.models.CosmosContainerResponse;
import com.azure.cosmos.models.CosmosDatabaseResponse;
import com.azure.cosmos.models.CosmosQueryRequestOptions;
import com.azure.cosmos.models.FeedResponse;
import com.azure.cosmos.models.PartitionKey;
import com.azure.cosmos.models.SqlQuerySpec;
import com.azure.cosmos.util.CosmosPagedFlux;
import com.multiclouddb.api.*;
import com.multiclouddb.api.query.TranslatedQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedConstruction;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CosmosQueryDemandTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("db", "items");

    @Test
    void provisioningSubscribesToTheSharedNativeClientBeforeReturning() {
        try (Fixture fixture = new Fixture()) {
            AtomicInteger completed = new AtomicInteger();
            var databaseResponse = mock(CosmosDatabaseResponse.class);
            var containerResponse = mock(CosmosContainerResponse.class);
            when(fixture.sdk.createDatabaseIfNotExists(ADDRESS.database())).thenReturn(Mono.fromSupplier(() -> {
                completed.incrementAndGet();
                return databaseResponse;
            }));
            when(fixture.database.createContainerIfNotExists(any(CosmosContainerProperties.class)))
                    .thenReturn(Mono.fromSupplier(() -> {
                        completed.incrementAndGet();
                        return containerResponse;
                    }));
            fixture.client.ensureDatabase(ADDRESS.database());
            assertEquals(1, completed.get());
            fixture.client.ensureContainer(ADDRESS);
            assertEquals(2, completed.get());
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false,0", "false,true,7", "true,false,0", "true,true,7"})
    void requestsOnePageAndCancelsBeforeFurtherConsumption(
            boolean translated, boolean scheduled, int size) throws Exception {
        var scheduler = Schedulers.newSingle("cosmos-query-test");
        try (Fixture fixture = new Fixture()) {
            AtomicInteger fetched = new AtomicInteger();
            AtomicInteger cancelled = new AtomicInteger();
            List<Long> requests = new ArrayList<>();
            FeedResponse<Object> first = page(List.of(Map.of("id", "first")), "next");
            Flux<FeedResponse<Object>> source = Flux.<FeedResponse<Object>>generate(sink -> {
                fetched.incrementAndGet();
                sink.next(first);
            }).hide().doOnRequest(requests::add).doOnCancel(cancelled::incrementAndGet);
            if (scheduled) {
                source = source.subscribeOn(scheduler);
            }
            fixture.pages(source, size == 0 ? 100 : size, null);
            var builder = QueryRequest.builder().partitionKey("tenant").limit(1);
            if (size != 0) builder.maxPageSize(size);
            var result = fixture.query(translated, builder.build());
            CountDownLatch drained = new CountDownLatch(1);
            scheduler.schedule(drained::countDown);
            assertTrue(drained.await(5, TimeUnit.SECONDS));
            assertEquals(List.of(Map.of("id", "first")), result.items());
            assertEquals("next", result.continuationToken());
            assertEquals(2.5, result.diagnostics().requestCharge());
            assertEquals(1, fetched.get(), "No second page generation, even after scheduled delivery");
            assertEquals(List.of(1L), requests, "Immediate upstream demand is capped, not unbounded");
            assertTrue(cancelled.get() > 0);
            var options = org.mockito.ArgumentCaptor.forClass(CosmosQueryRequestOptions.class);
            verify(fixture.container).queryItems(any(SqlQuerySpec.class), options.capture(), eq(Object.class));
            assertEquals(1, options.getValue().getMaxBufferedItemCount());
            assertEquals(new PartitionKey("tenant"), options.getValue().getPartitionKey());
            verify(fixture.builders.constructed().get(0), never()).buildClient();
            verify(fixture.builders.constructed().get(0), times(1)).buildAsyncClient();
        } finally {
            scheduler.dispose();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesEmptyPagesAndResumesWithoutSkippingThem(boolean translated) {
        try (Fixture fixture = new Fixture()) {
            fixture.pages(Flux.just(page(List.of(), "resume")), 3, null);
            var empty = fixture.query(translated, QueryRequest.builder().maxPageSize(3).build());
            assertTrue(empty.items().isEmpty());
            assertEquals("resume", empty.continuationToken());
            assertEquals(2.5, empty.diagnostics().requestCharge());
            fixture.pages(Flux.just(page(List.of(Map.of("id", "last")), null)), 3, "resume");
            var last = fixture.query(translated, QueryRequest.builder()
                    .maxPageSize(3).continuationToken(empty.continuationToken()).build());
            assertEquals(List.of(Map.of("id", "last")), last.items());
            assertNull(last.continuationToken());
            fixture.pages(Flux.empty(), 3, null);
            var noPage = fixture.query(translated, QueryRequest.builder().maxPageSize(3).build());
            assertTrue(noPage.items().isEmpty());
            assertNull(noPage.continuationToken());
        }
    }

    @ParameterizedTest
    @CsvSource({"false,400,INVALID_REQUEST,false", "true,429,THROTTLED,true",
            "false,503,TRANSIENT_FAILURE,true", "true,503,TRANSIENT_FAILURE,true"})
    void mapsReactiveFailureBeforeFirstPage(boolean translated, int status,
            MulticloudDbErrorCategory category, boolean retryable) {
        try (Fixture fixture = new Fixture()) {
            CosmosException failure = mock(CosmosException.class);
            when(failure.getStatusCode()).thenReturn(status);
            when(failure.getMessage()).thenReturn("query failed");
            when(failure.getActivityId()).thenReturn("failed-query");
            when(failure.getRequestCharge()).thenReturn(1d);
            when(failure.getResponseHeaders()).thenReturn(Map.of("x-ms-request-charge", "1"));
            fixture.pages(Flux.error(failure), 100, null);
            var result = assertThrows(MulticloudDbException.class,
                    () -> fixture.query(translated, QueryRequest.builder().build()));
            assertSame(failure, result.getCause());
            assertEquals(category, result.error().category());
            assertEquals(retryable, result.error().retryable());
            assertEquals(status, result.diagnostics().statusCode());
            assertEquals("failed-query", result.diagnostics().requestId());
        }
    }

    @SuppressWarnings("unchecked")
    private static FeedResponse<Object> page(List<Object> items, String token) {
        FeedResponse<Object> page = mock(FeedResponse.class);
        when(page.getResults()).thenReturn(items);
        when(page.getContinuationToken()).thenReturn(token);
        when(page.getRequestCharge()).thenReturn(2.5);
        when(page.getResponseHeaders()).thenReturn(Map.of("x-ms-request-charge", "2.5"));
        return page;
    }

    private static final class Fixture implements AutoCloseable {
        final CosmosAsyncClient sdk = mock(CosmosAsyncClient.class);
        final CosmosAsyncDatabase database = mock(CosmosAsyncDatabase.class);
        final CosmosAsyncContainer container = mock(CosmosAsyncContainer.class);
        final MockedConstruction<CosmosClientBuilder> builders;
        final CosmosProviderClient client;

        Fixture() {
            when(sdk.getDatabase(ADDRESS.database())).thenReturn(database);
            when(database.getContainer(ADDRESS.collection())).thenReturn(container);
            builders = mockConstruction(CosmosClientBuilder.class, withSettings().defaultAnswer(RETURNS_SELF),
                    (builder, context) -> when(builder.buildAsyncClient()).thenReturn(sdk));
            client = new CosmosProviderClient(MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS)
                    .connection(Map.of("endpoint", "https://example.documents.azure.com", "key", "dGVzdA=="))
                    .build());
        }

        @SuppressWarnings("unchecked")
        void pages(Flux<FeedResponse<Object>> responses, int size, String token) {
            CosmosPagedFlux<Object> pages = mock(CosmosPagedFlux.class);
            if (token == null) {
                when(pages.byPage(size)).thenReturn(responses);
            } else {
                when(pages.byPage(token, size)).thenReturn(responses);
            }
            when(container.queryItems(any(SqlQuerySpec.class), any(CosmosQueryRequestOptions.class), eq(Object.class)))
                    .thenReturn(pages);
        }

        QueryPage query(boolean translated, QueryRequest request) {
            return translated
                    ? client.queryWithTranslation(ADDRESS, TranslatedQuery.withNamedParameters(
                            "SELECT * FROM c", "1=1", Map.of()), request, null)
                    : client.query(ADDRESS, request, null);
        }

        @Override
        public void close() {
            client.close();
            verify(sdk, times(1)).close();
            builders.close();
        }
    }
}
