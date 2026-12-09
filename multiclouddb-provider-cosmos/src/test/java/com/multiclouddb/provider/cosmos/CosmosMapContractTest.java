// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.cosmos;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.azure.cosmos.*;
import com.azure.cosmos.models.CosmosItemRequestOptions;
import com.azure.cosmos.models.CosmosItemResponse;
import com.azure.cosmos.models.CosmosPatchOperations;
import com.azure.cosmos.models.CosmosPatchItemRequestOptions;
import com.azure.cosmos.models.CosmosQueryRequestOptions;
import com.azure.cosmos.models.CosmosContainerProperties;
import com.azure.cosmos.models.FeedResponse;
import com.azure.cosmos.models.PartitionKey;
import com.azure.cosmos.models.SqlQuerySpec;
import com.azure.cosmos.util.CosmosPagedFlux;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.multiclouddb.api.*;
import com.multiclouddb.api.changefeed.ChangeFeedConfig;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedConstruction;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Native boundary tests run before provider-local shading. */
class CosmosMapContractTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("database", "documents");
    private static final MulticloudDbKey KEY = MulticloudDbKey.of("tenant", "record");
    private static final TypeReference<Batch<Customer>> BATCH = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    record Customer(String displayName) {}

    @JsonIgnoreProperties("keep")
    static class AnnotatedMap extends LinkedHashMap<String, Object> {}

    // The application, not the adapter, chooses how provider root metadata is handled.
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Batch<T>(String batchName, LocalDate createdOn, List<T> items, int quantity, double ratio) {}

    @Test
    void managementCapabilityFailureRetainsNativeDiagnostics() throws Exception {
        Assumptions.assumeTrue(CosmosCapabilities.CAPABILITIES.isSupported(
                Capability.EXTENDED_CHANGE_FEED_HISTORY), "Change Feed is temporarily disabled");
        CosmosAsyncClient sdk = mock(CosmosAsyncClient.class);
        CosmosAsyncDatabase database = mock(CosmosAsyncDatabase.class);
        when(sdk.getDatabase(ADDRESS.database())).thenReturn(database);
        CosmosException nativeError = mock(CosmosException.class);
        when(nativeError.getStatusCode()).thenReturn(400);
        when(nativeError.getMessage()).thenReturn("Continuous Backup is required");
        when(nativeError.getActivityId()).thenReturn("management-id");
        when(nativeError.getRequestCharge()).thenReturn(1d);
        when(nativeError.getResponseHeaders()).thenReturn(Map.of("x-ms-request-charge", "1"));
        when(database.createContainerIfNotExists(any(CosmosContainerProperties.class))).thenReturn(Mono.error(nativeError));
        try (MockedConstruction<CosmosClientBuilder> ignored = mockConstruction(CosmosClientBuilder.class,
                withSettings().defaultAnswer(RETURNS_SELF),
                (builder, context) -> when(builder.buildAsyncClient()).thenReturn(sdk));
             MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                     .provider(ProviderId.COSMOS)
                     .connection(Map.of("endpoint", "https://example.documents.azure.com:443/", "key", "dGVzdA=="))
                     .changeFeed(ChangeFeedConfig.builder().extendedRetention(Duration.ofDays(7)).build())
                     .build())) {
            var failure = assertThrows(MulticloudDbException.class, () -> client.ensureContainer(ADDRESS));
            assertEquals(MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY, failure.error().category());
            assertEquals("continuous_backup_required", failure.error().providerDetails().get("reason"));
            assertSame(nativeError, failure.getCause());
            assertEquals("management-id", failure.diagnostics().requestId());
            assertEquals(400, failure.diagnostics().statusCode());
            assertEquals(StatusCodeDomain.HTTP, failure.diagnostics().statusCodeDomain());
            assertEquals(1, failure.diagnostics().consumption().amount());
            assertEquals(OperationOutcome.FAILURE, failure.diagnostics().outcome());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void queryResponsesRetainPageMetadataWithoutInventingStatusOrConsumption() throws Exception {
        CosmosAsyncClient sdk = mock(CosmosAsyncClient.class);
        CosmosAsyncDatabase database = mock(CosmosAsyncDatabase.class);
        CosmosAsyncContainer container = mock(CosmosAsyncContainer.class);
        CosmosPagedFlux<Object> pages = mock(CosmosPagedFlux.class);
        FeedResponse<Object> page = mock(FeedResponse.class);
        when(sdk.getDatabase(ADDRESS.database())).thenReturn(database);
        when(database.getContainer(ADDRESS.collection())).thenReturn(container);
        when(container.queryItems(any(SqlQuerySpec.class), any(CosmosQueryRequestOptions.class), eq(Object.class)))
                .thenReturn(pages);
        when(pages.byPage(anyInt())).thenReturn(Flux.just(page));
        when(page.getResults()).thenReturn(List.of(Map.of("name", "Ada")));
        when(page.getContinuationToken()).thenReturn("next-page");
        when(page.getActivityId()).thenReturn("query-activity");
        when(page.getSessionToken()).thenReturn("session");
        when(page.getRequestCharge()).thenReturn(2.5);
        when(page.getResponseHeaders()).thenReturn(Map.of("X-Ms-Request-Charge", "2.5", "ETag", "\"page-etag\""));

        try (MockedConstruction<CosmosClientBuilder> ignored = mockConstruction(CosmosClientBuilder.class,
                withSettings().defaultAnswer(RETURNS_SELF),
                (builder, context) -> when(builder.buildAsyncClient()).thenReturn(sdk));
             MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                     .provider(ProviderId.COSMOS)
                     .connection(Map.of("endpoint", "https://example.documents.azure.com:443/", "key", "dGVzdA=="))
                     .build())) {
            for (QueryRequest query : List.of(QueryRequest.builder().build(),
                    QueryRequest.builder().nativeExpression("SELECT * FROM c").build(),
                    QueryRequest.builder().expression("name = @name").parameters(Map.of("name", "Ada")).build())) {
                var result = client.query(ADDRESS, query);
                assertEquals(List.of(Map.of("name", "Ada")), result.items());
                assertEquals("next-page", result.continuationToken());
                var diag = result.diagnostics();
                assertEquals("query-activity", diag.requestId());
                assertEquals("session", diag.sessionToken());
                assertEquals("\"page-etag\"", diag.etag());
                assertEquals(2.5, diag.consumption().amount());
                assertEquals(ResourceConsumption.Unit.COSMOS_REQUEST_UNIT, diag.consumption().unit());
                assertEquals(ResourceConsumption.Coverage.UNKNOWN, diag.consumption().coverage());
                assertEquals(2.5, diag.requestCharge());
                assertEquals(1, diag.itemCount());
                assertEquals(OperationOutcome.SUCCESS, diag.outcome());
                assertEquals("query", diag.operation());
                assertNotNull(diag.startTime());
                assertNotNull(diag.endTime());
                assertFalse(diag.duration().isNegative());
                assertNull(diag.statusCode(), "FeedResponse has no public HTTP status");
                assertNull(diag.statusCodeDomain());
            }
            UUID correlation = UUID.fromString("12345678-1234-1234-1234-123456789abc");
            when(page.getActivityId()).thenReturn(null);
            when(page.getCorrelationActivityId()).thenReturn(correlation);
            when(page.getResults()).thenReturn(List.of());
            when(page.getRequestCharge()).thenReturn(0d);
            when(page.getResponseHeaders()).thenReturn(Map.of("x-ms-request-charge", "0"));
            var zero = client.query(ADDRESS, QueryRequest.builder().build()).diagnostics();
            assertEquals(correlation.toString(), zero.requestId());
            assertEquals(0, zero.consumption().amount());
            assertEquals(0, zero.itemCount());

            for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
                when(page.getRequestCharge()).thenReturn(invalid);
                when(page.getResponseHeaders()).thenReturn(Map.of("x-ms-request-charge", Double.toString(invalid)));
                var result = client.query(ADDRESS, QueryRequest.builder().build());
                assertEquals(List.of(), result.items());
                assertEquals("next-page", result.continuationToken());
                var diagnostics = result.diagnostics();
                assertEquals(OperationOutcome.SUCCESS, diagnostics.outcome());
                assertEquals(correlation.toString(), diagnostics.requestId());
                assertEquals("session", diagnostics.sessionToken());
                assertNull(diagnostics.statusCode());
                assertNull(diagnostics.consumption());
                assertEquals(0, diagnostics.requestCharge());
            }

            when(page.getCorrelationActivityId()).thenReturn(null);
            when(page.getSessionToken()).thenReturn(null);
            when(page.getResponseHeaders()).thenReturn(Map.of());
            var absent = client.query(ADDRESS, QueryRequest.builder().build()).diagnostics();
            assertNull(absent.requestId());
            assertNull(absent.consumption());
            assertNull(absent.etag());
            assertNull(absent.sessionToken());
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<MulticloudDbKey> KEYS = List.of(
            MulticloudDbKey.of("tenant", "record"), MulticloudDbKey.of("tenant"));
    private static final List<OperationOptions> OPTIONS = List.of(
            OperationOptions.defaults(), OperationOptions.builder().ttlSeconds(120).build());

    @ParameterizedTest
    @CsvSource({"0, true", "2.5, true", "-1, false", "NaN, false", "Infinity, false", "-Infinity, false"})
    @SuppressWarnings({"unchecked", "rawtypes"})
    void pointResponsesRetainConsumptionAndAbsorbed404Diagnostics(double charge, boolean validCharge) throws Exception {
        CosmosAsyncClient sdk = mock(CosmosAsyncClient.class);
        CosmosAsyncDatabase database = mock(CosmosAsyncDatabase.class);
        CosmosAsyncContainer container = mock(CosmosAsyncContainer.class);
        CosmosItemResponse<Map> response = mock(CosmosItemResponse.class);
        when(sdk.getDatabase(ADDRESS.database())).thenReturn(database);
        when(database.getContainer(ADDRESS.collection())).thenReturn(container);
        when(container.createItem(any(Map.class), any(PartitionKey.class), any(CosmosItemRequestOptions.class)))
                .thenReturn(Mono.just(response));
        when(container.patchItem(anyString(), any(PartitionKey.class), any(CosmosPatchOperations.class),
                any(CosmosPatchItemRequestOptions.class), eq(Map.class))).thenReturn(Mono.just(response));
        when(container.upsertItem(any(Map.class), any(PartitionKey.class), any(CosmosItemRequestOptions.class)))
                .thenReturn(Mono.just(response));
        when(response.getStatusCode()).thenReturn(201);
        when(response.getActivityId()).thenReturn("activity");
        when(response.getRequestCharge()).thenReturn(charge);
        when(response.getResponseHeaders()).thenReturn(Map.of("x-ms-request-charge", Double.toString(charge)));
        when(response.getETag()).thenReturn("\"written-etag\"");
        when(response.getSessionToken()).thenReturn("0:-1#123");
        when(response.getItem()).thenReturn(Map.of("name", "Ada"));
        CosmosException notFound = mock(CosmosException.class);
        when(notFound.getStatusCode()).thenReturn(404);
        when(notFound.getActivityId()).thenReturn("missing");
        when(notFound.getRequestCharge()).thenReturn(charge);
        when(notFound.getResponseHeaders()).thenReturn(Map.of(
                "X-Ms-Request-Charge", Double.toString(charge),
                "ETag", "\"error-etag\"", "X-Ms-Session-Token", "0:-1#456"));
        when(container.readItem(anyString(), any(PartitionKey.class), any(CosmosItemRequestOptions.class), eq(Map.class)))
                .thenReturn(Mono.just(response), Mono.error(notFound));
        when(container.deleteItem(anyString(), any(PartitionKey.class), any(CosmosItemRequestOptions.class)))
                .thenReturn(Mono.error(notFound));
        try (MockedConstruction<CosmosClientBuilder> ignored = mockConstruction(CosmosClientBuilder.class,
                withSettings().defaultAnswer(RETURNS_SELF),
                (builder, context) -> when(builder.buildAsyncClient()).thenReturn(sdk));
             MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                     .provider(ProviderId.COSMOS)
                     .connection(Map.of("endpoint", "https://example.documents.azure.com:443/", "key", "dGVzdA=="))
                     .build())) {
            for (var write : List.of(client.create(ADDRESS, KEY, Map.of()),
                    client.update(ADDRESS, KEY, Map.of("name", "Ada")), client.upsert(ADDRESS, KEY, Map.of()))) {
                var diag = write.diagnostics();
                assertEquals(OperationOutcome.SUCCESS, diag.outcome());
                assertEquals(201, diag.statusCode());
                assertEquals(StatusCodeDomain.HTTP, diag.statusCodeDomain());
                assertEquals("activity", diag.requestId());
                assertEquals("\"written-etag\"", diag.etag());
                assertEquals("0:-1#123", diag.sessionToken());
                assertConsumption(diag, charge, validCharge);
            }
            verify(response, never()).getItem();
            var successfulRead = client.read(ADDRESS, KEY);
            assertEquals(Map.of("name", "Ada"), successfulRead.result().document());
            assertEquals(OperationOutcome.SUCCESS, successfulRead.diagnostics().outcome());
            assertConsumption(successfulRead.diagnostics(), charge, validCharge);
            var read = client.read(ADDRESS, KEY);
            assertNull(read.result());
            assertEquals(OperationOutcome.NOT_FOUND, read.diagnostics().outcome());
            assertConsumption(read.diagnostics(), charge, validCharge);
            assertEquals("\"error-etag\"", read.diagnostics().etag());
            assertEquals("0:-1#456", read.diagnostics().sessionToken());
            var delete = client.delete(ADDRESS, KEY);
            assertEquals(OperationOutcome.SUCCESS, delete.diagnostics().outcome());
            assertEquals(404, delete.diagnostics().statusCode());
            assertConsumption(delete.diagnostics(), charge, validCharge);
            assertEquals("\"error-etag\"", delete.diagnostics().etag());
            assertEquals("0:-1#456", delete.diagnostics().sessionToken());
            when(notFound.getStatusCode()).thenReturn(503);
            var failure = assertThrows(MulticloudDbException.class, () -> client.read(ADDRESS, KEY));
            assertEquals(MulticloudDbErrorCategory.TRANSIENT_FAILURE, failure.error().category());
            assertTrue(failure.error().retryable());
            assertSame(notFound, failure.getCause());
            assertEquals(503, failure.diagnostics().statusCode());
            assertEquals(OperationOutcome.FAILURE, failure.diagnostics().outcome());
            assertConsumption(failure.diagnostics(), charge, validCharge);
            assertEquals("\"error-etag\"", failure.diagnostics().etag());
            assertEquals("0:-1#456", failure.diagnostics().sessionToken());
            when(response.getResponseHeaders()).thenReturn(Map.of());
            assertNull(client.create(ADDRESS, KEY, Map.of()).diagnostics().consumption());
            verify(container, times(3)).readItem(anyString(), any(PartitionKey.class),
                    any(CosmosItemRequestOptions.class), eq(Map.class));
        }
    }

    private static void assertConsumption(OperationDiagnostics diagnostics, double charge, boolean validCharge) {
        if (validCharge) {
            assertNotNull(diagnostics.consumption());
            assertEquals(charge, diagnostics.consumption().amount());
            assertEquals(ResourceConsumption.Unit.COSMOS_REQUEST_UNIT, diagnostics.consumption().unit());
            assertEquals(ResourceConsumption.Coverage.UNKNOWN, diagnostics.consumption().coverage());
        } else {
            assertNull(diagnostics.consumption());
        }
    }

    @Test
    void invalidRequestChargeEmitsWarning() {
        Logger logger = (Logger) LoggerFactory.getLogger(CosmosDiagnosticsMapper.class);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.WARN);
        try {
            CosmosItemResponse<?> response = mock(CosmosItemResponse.class);
            when(response.getStatusCode()).thenReturn(201);
            for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
                appender.list.clear();
                when(response.getRequestCharge()).thenReturn(invalid);
                when(response.getResponseHeaders()).thenReturn(Map.of("x-ms-request-charge", Double.toString(invalid)));
                assertNull(CosmosDiagnosticsMapper.from(response, OperationNames.CREATE).consumption());
                assertEquals(1, appender.list.size());
                assertEquals(Level.WARN, appender.list.get(0).getLevel());
                assertTrue(appender.list.get(0).getFormattedMessage().contains("invalid request charge op=create"));
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(originalLevel);
        }
    }

    @Test
    void cosmosCustomerMappingThroughActualClientAndProvider() throws Exception {
        CosmosAsyncClient nativeClient = mock(CosmosAsyncClient.class);
        CosmosAsyncDatabase database = mock(CosmosAsyncDatabase.class);
        CosmosAsyncContainer container = mock(CosmosAsyncContainer.class);
        @SuppressWarnings("unchecked")
        CosmosItemResponse<Map> response = mock(CosmosItemResponse.class);
        AtomicReference<Map<String, Object>> written = new AtomicReference<>();
        AtomicReference<Map<String, Object>> readFixture = new AtomicReference<>();
        when(nativeClient.getDatabase(ADDRESS.database())).thenReturn(database);
        when(database.getContainer(ADDRESS.collection())).thenReturn(container);
        when(container.createItem(any(Map.class), any(PartitionKey.class), any(CosmosItemRequestOptions.class)))
                .thenAnswer(call -> {
                    written.set(new LinkedHashMap<>(call.<Map<String, Object>>getArgument(0)));
                    assertEquals(new PartitionKey(KEY.partitionKey()), call.getArgument(1));
                    return Mono.just(response);
                });
        when(container.upsertItem(any(Map.class), any(PartitionKey.class), any(CosmosItemRequestOptions.class)))
                .thenAnswer(call -> { written.set(new LinkedHashMap<>(call.<Map<String, Object>>getArgument(0))); return Mono.just(response); });
        when(container.readItem(eq(KEY.sortKey()), any(PartitionKey.class),
                any(CosmosItemRequestOptions.class), eq(Map.class))).thenReturn(Mono.just(response));
        when(response.getItem()).thenAnswer(call -> readFixture.get());

        try (MockedConstruction<CosmosClientBuilder> ignored = mockConstruction(CosmosClientBuilder.class,
                withSettings().defaultAnswer(RETURNS_SELF),
                (builder, context) -> when(builder.buildAsyncClient()).thenReturn(nativeClient));
             MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                     .provider(ProviderId.COSMOS)
                     .connection(Map.of("endpoint", "https://example.documents.azure.com:443/", "key", "dGVzdA=="))
                     .build())) {
            exercise(client, written::get, readFixture::set, Function.identity());
            assertEquals(KEY.sortKey(), readFixture.get().get("id"));
            assertEquals(KEY.partitionKey(), readFixture.get().get("partitionKey"));
            verify(container, atLeast(2)).createItem(any(Map.class), any(PartitionKey.class),
                    any(CosmosItemRequestOptions.class));
            assertLiteralMapParity(client, written::get, Function.identity());
            assertEquals(0.1D, written.get().get("double_value"));
            assertEquals(9_007_199_254_740_991L, written.get().get("integer_value"));
            readFixture.set(new LinkedHashMap<>(Map.of("legacyLong", Long.MAX_VALUE,
                    "legacyDecimal", new BigDecimal("1.00"),
                    "legacyInteger", new BigInteger("123456789012345678901234567890"))));
            assertEquals(readFixture.get(), client.read(ADDRESS, KEY).result().document(),
                    "new write restrictions must not restrict previously readable native numbers");

            readFixture.get().put("_etag", "provider-value");
            assertFalse(client.read(ADDRESS, KEY).result().document().containsKey("_etag"));
            assertTrue(readFixture.get().containsKey("_etag"), "provider read must not mutate the fixture");
            for (Map<String, Object> invalid : List.<Map<String, Object>>of(
                    Map.of("private-field", new Object()), Map.of("private-field", new byte[]{1, 2}))) {
                readFixture.set(invalid);
                assertReadPayloadFailure(client, ProviderId.COSMOS);
            }
            assertValidationBeforeNativeOperation(client, container);
        }
        verify(nativeClient).close();
    }

    private static <R> void exercise(MulticloudDbClient client, Supplier<R> captured, Consumer<R> readFixture,
                                    Function<R, ?> comparable) {
        AtomicInteger serialized = new AtomicInteger();
        AtomicInteger deserialized = new AtomicInteger();
        ObjectMapper mapper = configuredMapper(serialized, deserialized);
        Batch<Customer> source = new Batch<>("customers", LocalDate.of(2026, 10, 6),
                List.of(new Customer("Ada")), 3, 1.5);
        Map<String, Object> encoded = mapper.convertValue(source, MAP);
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("batch_name", "customers");
        baseline.put("created_on", "2026/10/06");
        baseline.put("items", List.of(Map.of("display_name", "Ada")));
        baseline.put("quantity", 3);
        baseline.put("ratio", 1.5);
        assertEquals(baseline, encoded);

        client.create(ADDRESS, KEY, encoded);
        R create = captured.get();
        readFixture.accept(create);
        Map<String, Object> createRead = client.read(ADDRESS, KEY).result().document();
        assertEquals(source, mapper.convertValue(createRead, BATCH));
        client.create(ADDRESS, KEY, baseline);
        assertEquals(comparable.apply(create), comparable.apply(captured.get()));

        client.upsert(ADDRESS, KEY, encoded);
        R upsert = captured.get();
        readFixture.accept(upsert);
        Map<String, Object> upsertRead = client.read(ADDRESS, KEY).result().document();
        JsonNode before = mapper.valueToTree(upsertRead);
        assertEquals(source, mapper.convertValue(upsertRead, BATCH));
        assertEquals(before, mapper.valueToTree(upsertRead));
        client.upsert(ADDRESS, KEY, baseline);
        assertEquals(comparable.apply(upsert), comparable.apply(captured.get()));

        assertEquals(1, serialized.get(), "internal provider mappers must not re-run customer DTO serialization");
        assertEquals(2, deserialized.get());
        assertEquals(baseline, encoded, "client/provider must not mutate encoded input");
        assertEquals("Ada", source.items().get(0).displayName());

        PlainCustomerMapping plainCodec = new PlainCustomerMapping();
        PlainCustomerMapping.Customer plain = new PlainCustomerMapping.Customer("Grace", 7);
        Map<String, Object> independent = plainCodec.toMap(plain);
        client.create(ADDRESS, KEY, independent);
        readFixture.accept(captured.get());
        assertEquals(plain, plainCodec.fromMap(client.read(ADDRESS, KEY).result().document()));
        client.upsert(ADDRESS, KEY, independent);
        readFixture.accept(captured.get());
        assertEquals(plain, plainCodec.fromMap(client.read(ADDRESS, KEY).result().document()));

        Map<String, Object> sixKinds = new LinkedHashMap<>();
        sixKinds.put("nothing", null);
        sixKinds.put("flag", true);
        sixKinds.put("text", "AQI=");
        sixKinds.put("number", 7);
        sixKinds.put("object", Map.of("inner", false));
        sixKinds.put("array", Arrays.asList(null, true, "text", 2, Map.of()));
        client.create(ADDRESS, KEY, sixKinds);
        readFixture.accept(captured.get());
        Map<String, Object> readSixKinds = client.read(ADDRESS, KEY).result().document();
        assertNeutralFields(sixKinds, readSixKinds);
        client.upsert(ADDRESS, KEY, sixKinds);
        readFixture.accept(captured.get());
        Map<String, Object> upsertSixKinds = client.read(ADDRESS, KEY).result().document();
        assertNeutralFields(sixKinds, upsertSixKinds);

        List<Object> callerList = new ArrayList<>(List.of("original"));
        Map<String, Object> callerInput = new LinkedHashMap<>(Map.of("nested", callerList));
        client.create(ADDRESS, KEY, callerInput);
        readFixture.accept(captured.get());
        callerList.clear();
        callerInput.clear();
        Map<String, Object> detached = client.read(ADDRESS, KEY).result().document();
        assertEquals(List.of("original"), detached.get("nested"), "write must not retain caller containers");
        assertInstanceOf(List.class, detached.get("nested")).clear();
        detached.clear();
        assertEquals(List.of("original"), client.read(ADDRESS, KEY).result().document().get("nested"),
                "returned containers must be mutable and detached from the native response");
    }

    private static void assertNeutralFields(Map<String, Object> expected, Map<String, Object> actual) {
        expected.forEach((name, value) -> {
            assertTrue(actual.containsKey(name));
            if (value instanceof Number number) {
                assertEquals(number.longValue(), ((Number) actual.get(name)).longValue());
            } else {
                assertEquals(value, actual.get(name));
            }
        });
    }

    private static void assertReadPayloadFailure(MulticloudDbClient client, ProviderId provider) {
        MulticloudDbException failure = assertThrows(MulticloudDbException.class, () -> client.read(ADDRESS, KEY).result());
        assertEquals(MulticloudDbErrorCategory.PROVIDER_ERROR, failure.error().category());
        assertEquals(provider, failure.error().provider());
        assertEquals("read", failure.error().operation());
        assertFalse(failure.error().retryable());
        assertEquals(Map.of("reason", "invalid_document_payload"), failure.error().providerDetails());
        assertEquals("Provider response cannot be represented as neutral data.", failure.error().message());
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
    }

    private static <R> void assertLiteralMapParity(MulticloudDbClient client, Supplier<R> captured,
                                                  Function<R, ?> comparable) {
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("partitionKey", "business");
        baseline.put("sortKey", "business");
        baseline.put("id", "business");
        baseline.put("double_value", 0.1D);
        baseline.put("integer_value", 9_007_199_254_740_991L);
        baseline.put("nested", Map.of("double", 1E-130));
        baseline.put("nullable", null);
        Map<String, Object> encoded = new LinkedHashMap<>(baseline);
        client.upsert(ADDRESS, KEY, encoded);
        Object actual = comparable.apply(captured.get());
        client.upsert(ADDRESS, KEY, baseline);
        assertEquals(actual, comparable.apply(captured.get()),
                "application-owned Map and literal Map must have the same native representation");
        assertEquals(baseline, encoded);
        assertEquals("business", baseline.get("partitionKey"));
    }

    private static void assertValidationBeforeNativeOperation(MulticloudDbClient client, Object nativeBoundary) {
        clearInvocations(nativeBoundary);
        Object nested = Map.of();
        for (int i = 1; i < 33; i++) nested = List.of(nested);
        Map<String, Object> tooDeep = Map.of("field", nested);
        for (String operation : List.of("create", "update", "upsert")) {
            var failure = assertThrows(MulticloudDbException.class,
                    () -> write(client, operation, KEY, tooDeep, OperationOptions.defaults()));
            assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, failure.error().category());
            assertEquals(operation, failure.error().operation());
            assertFalse(failure.error().retryable());
            assertTrue(failure.getMessage().contains("depth 33 exceeds maximum 32 (root Map depth 0)"));
            verifyNoInteractions(nativeBoundary);
        }
        for (Object unsupported : List.of(Double.NaN, new byte[]{1}, java.nio.ByteBuffer.wrap(new byte[]{1}),
                Set.of("value"), new Object(), new java.util.concurrent.atomic.AtomicInteger(1))) {
            MulticloudDbException failure = assertThrows(MulticloudDbException.class,
                    () -> client.upsert(ADDRESS, KEY, Map.of("nested", List.of(unsupported))));
            assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, failure.error().category());
            assertTrue(failure.getMessage().contains(unsupported.getClass().getName()));
            assertTrue(failure.getMessage().contains(unsupported instanceof Double ? "must be finite" : "expected"));
            assertEquals(failure.error().message(), failure.getMessage());
            assertNull(failure.getCause());
            verifyNoInteractions(nativeBoundary);
        }
        Map<String, Object> cycle = new LinkedHashMap<>();
        cycle.put("self", cycle);
        assertThrows(MulticloudDbException.class, () -> client.create(ADDRESS, KEY, cycle));
        verifyNoInteractions(nativeBoundary);
    }

    private static ObjectMapper configuredMapper(AtomicInteger serialized, AtomicInteger deserialized) {
        SimpleModule module = new SimpleModule();
        module.addSerializer(LocalDate.class, new JsonSerializer<>() {
            @Override public void serialize(LocalDate date, JsonGenerator generator, SerializerProvider provider)
                    throws IOException {
                serialized.incrementAndGet();
                generator.writeString(date.toString().replace("-", "/"));
            }
        });
        module.addDeserializer(LocalDate.class, new JsonDeserializer<>() {
            @Override public LocalDate deserialize(JsonParser parser, DeserializationContext context)
                    throws IOException {
                deserialized.incrementAndGet();
                return LocalDate.parse(parser.getText().replace("/", "-"));
            }
        });
        return new ObjectMapper().registerModule(module)
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    }

    private static List<Map<String, Object>> fixtures() {
        var numbers = List.<Number>of(Integer.MIN_VALUE, Integer.MAX_VALUE,
                -9_007_199_254_740_991L, 9_007_199_254_740_991L,
                0.1D, -0.0D, 0.0D, 1E-130, -1E-130,
                9_007_199_254_740_991D, -9_007_199_254_740_991D);
        var fields = new LinkedHashMap<String, Object>();
        for (int i = 0; i < numbers.size(); i++) fields.put("n" + i, numbers.get(i));
        fields.put("strings", List.of("", "\"\\\b\f\n\r\t\u0001", "\u00e9\u4e2d",
                "\ud83d\ude80", "\ud800", "\udfff", "\u0001mcdb:json:{}", "{\"literal\":true}"));
        fields.put("fieldNames", Map.of("quote\"\\\n\u0001\u4e2d\ud800", "literal"));
        fields.put("nested", List.of(new LinkedHashMap<>(fields), Map.of(), List.of()));
        fields.put("nullValue", null);
        fields.put("flag", true);
        fields.put("partitionKey", "payload-pk");
        fields.put("sortKey", "payload-sk");
        fields.put("id", "payload-id");
        fields.put("ttl", 7);
        fields.put("ttlExpiry", 8L);
        fields.put("escaped", "\u0001mcdb:json:[]");
        var wide = new LinkedHashMap<String, Object>();
        for (int i = 0; i < 256; i++) wide.put("f" + i, List.of(i, "v" + i));
        Object deep = "leaf";
        for (int i = 0; i < 31; i++) deep = i % 2 == 0 ? List.of(deep) : Map.of("child", deep);
        return List.of(Map.of(), fields, wide,
                Map.of("deep", deep), Map.of("deep", List.of(deep)),
                Map.of("large", "x".repeat(409600)));
    }

    private static int containerDepth(JsonNode value) {
        if (!value.isContainerNode()) return 0;
        int maximum = 0;
        for (JsonNode child : value) maximum = Math.max(maximum, containerDepth(child));
        return 1 + maximum;
    }

    private static void write(MulticloudDbClient client, String operation, MulticloudDbKey key,
                              Map<String, Object> document, OperationOptions options) {
        switch (operation) {
            case "create" -> client.create(ADDRESS, key, document, options);
            case "update" -> client.update(ADDRESS, key, document, options);
            case "upsert" -> client.upsert(ADDRESS, key, document, options);
            default -> throw new AssertionError(operation);
        }
    }

    @Test
    void updateUsesOnePatchWithLiteralPathsAndNormalizesNativeFailures() throws Exception {
        CosmosAsyncClient sdk = mock(CosmosAsyncClient.class);
        CosmosAsyncDatabase database = mock(CosmosAsyncDatabase.class);
        CosmosAsyncContainer container = mock(CosmosAsyncContainer.class);
        when(sdk.getDatabase(ADDRESS.database())).thenReturn(database);
        when(database.getContainer(ADDRESS.collection())).thenReturn(container);
        @SuppressWarnings("unchecked")
        CosmosItemResponse<Map> response = mock(CosmosItemResponse.class);
        when(container.patchItem(anyString(), any(PartitionKey.class), any(CosmosPatchOperations.class),
                any(CosmosPatchItemRequestOptions.class), eq(Map.class))).thenReturn(Mono.just(response));
        CosmosPatchOperations patch = mock(CosmosPatchOperations.class, RETURNS_SELF);
        try (var patches = mockStatic(CosmosPatchOperations.class);
             var builders = mockConstruction(CosmosClientBuilder.class,
                     withSettings().defaultAnswer(RETURNS_SELF),
                     (builder, context) -> when(builder.buildAsyncClient()).thenReturn(sdk));
             MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                     .provider(ProviderId.COSMOS)
                     .connection(Map.of("endpoint", "https://example.documents.azure.com:443/", "key", "dGVzdA=="))
                     .build())) {
            patches.when(CosmosPatchOperations::create).thenReturn(patch);
            var fields = new LinkedHashMap<String, Object>();
            fields.put("z", List.of(1, "two"));
            fields.put("a/b~c", Map.of("kept", true));
            fields.put("a.b", null);
            fields.put(".", Map.of());
            fields.put("/", List.of());
            fields.put("~", -9_007_199_254_740_991L);
            for (int i = 6; i < 10; i++) fields.put("f" + i, i);
            var before = new LinkedHashMap<>(fields);
            for (var key : KEYS) {
                clearInvocations(container, patch);
                client.update(ADDRESS, key, fields);
                verify(container).patchItem(
                        eq(key.sortKey() == null ? key.partitionKey() : key.sortKey()),
                        eq(new PartitionKey(key.partitionKey())), same(patch),
                        argThat(options -> Boolean.FALSE.equals(options.isContentResponseOnWriteEnabled())),
                        eq(Map.class));
                verifyNoMoreInteractions(container);
                var order = inOrder(patch);
                order.verify(patch).set("/.", fields.get("."));
                order.verify(patch).set("/~1", fields.get("/"));
                order.verify(patch).set("/a.b", null);
                order.verify(patch).set("/a~1b~0c", fields.get("a/b~c"));
                for (int i = 6; i < 10; i++) order.verify(patch).set("/f" + i, i);
                order.verify(patch).set("/z", fields.get("z"));
                order.verify(patch).set("/~0", fields.get("~"));
                verifyNoMoreInteractions(patch);
                assertEquals(before, fields);
            }
            for (int status : new int[]{404, 413, 429}) {
                var nativeError = mock(CosmosException.class);
                when(nativeError.getStatusCode()).thenReturn(status);
                when(nativeError.getMessage()).thenReturn("native failure");
                when(container.patchItem(anyString(), any(PartitionKey.class), any(CosmosPatchOperations.class),
                        any(CosmosPatchItemRequestOptions.class), eq(Map.class))).thenReturn(Mono.error(nativeError));
                clearInvocations(container);
                var failure = assertThrows(MulticloudDbException.class,
                        () -> client.update(ADDRESS, KEY, fields));
                assertEquals(status == 404 ? MulticloudDbErrorCategory.NOT_FOUND : status == 413
                        ? MulticloudDbErrorCategory.INVALID_REQUEST : MulticloudDbErrorCategory.THROTTLED,
                        failure.error().category());
                assertEquals(status == 429, failure.error().retryable());
                assertEquals("update", failure.error().operation());
                assertEquals(status, failure.diagnostics().statusCode());
                assertEquals(StatusCodeDomain.HTTP, failure.diagnostics().statusCodeDomain());
                assertEquals(OperationOutcome.FAILURE, failure.diagnostics().outcome());
                assertSame(nativeError, failure.getCause());
                verify(container).patchItem(anyString(), any(PartitionKey.class), same(patch),
                        any(CosmosPatchItemRequestOptions.class), eq(Map.class));
                verifyNoMoreInteractions(container);
            }
        }
    }

    @Test
    void updatePreservesAnnotatedMapEntriesInNativeSerializedBody() throws Exception {
        CosmosAsyncClient sdk = mock(CosmosAsyncClient.class);
        CosmosAsyncDatabase database = mock(CosmosAsyncDatabase.class);
        CosmosAsyncContainer container = mock(CosmosAsyncContainer.class);
        when(sdk.getDatabase(ADDRESS.database())).thenReturn(database);
        when(database.getContainer(ADDRESS.collection())).thenReturn(container);
        @SuppressWarnings("unchecked")
        CosmosItemResponse<Map> response = mock(CosmosItemResponse.class);
        when(container.patchItem(anyString(), any(PartitionKey.class), any(CosmosPatchOperations.class),
                any(CosmosPatchItemRequestOptions.class), eq(Map.class))).thenAnswer(call -> {
                    // Tests run on the classpath; do not export native internals to the provider module.
                    Class<?> optionsType = Class.forName("com.azure.cosmos.implementation.RequestOptions");
                    byte[] body = (byte[]) Class.forName("com.azure.cosmos.implementation.patch.PatchUtil")
                            .getMethod("serializeCosmosPatchToByteArray", CosmosPatchOperations.class, optionsType)
                            .invoke(null, call.getArgument(2), optionsType.getConstructor().newInstance());
                    JsonNode value = MAPPER.readTree(body).at("/operations/0/value");
                    assertEquals(7, value.path("keep").intValue());
                    assertEquals("ok", value.path("other").textValue());
                    assertEquals(2, value.size());
                    return Mono.just(response);
                });
        try (var builders = mockConstruction(CosmosClientBuilder.class,
                withSettings().defaultAnswer(RETURNS_SELF),
                (builder, context) -> when(builder.buildAsyncClient()).thenReturn(sdk));
             MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                     .provider(ProviderId.COSMOS)
                     .connection(Map.of("endpoint", "https://example.documents.azure.com:443/", "key", "dGVzdA=="))
                     .build())) {
            var payload = new AnnotatedMap();
            payload.put("keep", 7);
            payload.put("other", "ok");
            client.update(ADDRESS, KEY, Map.of("payload", payload));
            assertEquals(Map.of("keep", 7, "other", "ok"), payload);
            verify(container).patchItem(eq(KEY.sortKey()), eq(new PartitionKey(KEY.partitionKey())),
                    any(CosmosPatchOperations.class), any(CosmosPatchItemRequestOptions.class), eq(Map.class));
            verifyNoMoreInteractions(container);
        }
    }

    @Test
    void cosmosFullWriteOperationsMatchLegacyNativeTreesAndReadFiltersBeforeValidation() throws Exception {
        CosmosAsyncClient sdk = mock(CosmosAsyncClient.class);
        CosmosAsyncDatabase database = mock(CosmosAsyncDatabase.class);
        CosmosAsyncContainer container = mock(CosmosAsyncContainer.class);
        @SuppressWarnings("unchecked")
        CosmosItemResponse<Map> response = mock(CosmosItemResponse.class);
        var captured = new AtomicReference<Map<String, Object>>();
        when(sdk.getDatabase(ADDRESS.database())).thenReturn(database);
        when(database.getContainer(ADDRESS.collection())).thenReturn(container);
        when(container.createItem(any(Map.class), any(PartitionKey.class), any(CosmosItemRequestOptions.class)))
                .thenAnswer(call -> { captured.set(call.getArgument(0)); return Mono.just(response); });
        when(container.upsertItem(any(Map.class), any(PartitionKey.class), any(CosmosItemRequestOptions.class)))
                .thenAnswer(call -> { captured.set(call.getArgument(0)); return Mono.just(response); });
        try (MockedConstruction<CosmosClientBuilder> ignored = mockConstruction(CosmosClientBuilder.class,
                withSettings().defaultAnswer(RETURNS_SELF),
                (builder, context) -> when(builder.buildAsyncClient()).thenReturn(sdk));
             MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                     .provider(ProviderId.COSMOS)
                     .connection(Map.of("endpoint", "https://example.documents.azure.com:443/", "key", "dGVzdA=="))
                     .build())) {
            for (Map<String, Object> input : fixtures()) {
                Map<String, Object> before = new LinkedHashMap<>(input);
                for (var key : KEYS) for (var options : OPTIONS) {
                    ObjectNode expected = MAPPER.convertValue(before, ObjectNode.class);
                    expected.put("id", key.sortKey() == null ? key.partitionKey() : key.sortKey());
                    expected.put("partitionKey", key.partitionKey());
                    if (options.ttlSeconds() != null) expected.put("ttl", options.ttlSeconds());
                    for (String op : List.of("create", "upsert")) {
                        clearInvocations(container);
                        write(client, op, key, input, options);
                        assertNativeTree(expected, MAPPER.valueToTree(captured.get()));
                        if (input.containsKey("deep")) {
                            int depth = containerDepth(MAPPER.valueToTree(captured.get().get("deep")));
                            assertTrue(depth == 31 || depth == 32);
                            assertEquals(containerDepth(MAPPER.valueToTree(input.get("deep"))), depth);
                        }
                        assertEquals(before, new LinkedHashMap<>(input));
                        assertEquals(1, mockingDetails(container).getInvocations().size());
                        var invocation = mockingDetails(container).getInvocations().iterator().next();
                        assertEquals(switch (op) {
                            case "create" -> "createItem";
                            default -> "upsertItem";
                        }, invocation.getMethod().getName());
                        assertEquals(new PartitionKey(key.partitionKey()),
                                invocation.getArgument(1));
                    }
                }
            }
            var nativeSizeFailure = mock(com.azure.cosmos.CosmosException.class);
            when(nativeSizeFailure.getStatusCode()).thenReturn(413);
            when(nativeSizeFailure.getMessage()).thenReturn("Request too large");
            when(nativeSizeFailure.getActivityId()).thenReturn("cosmos-size-request");
            when(nativeSizeFailure.getSubStatusCode()).thenReturn(0);
            when(nativeSizeFailure.getRequestCharge()).thenReturn(2.5);
            when(container.upsertItem(any(Map.class), any(PartitionKey.class), any(CosmosItemRequestOptions.class)))
                    .thenReturn(Mono.error(nativeSizeFailure));
            clearInvocations(container);
            var failure = assertThrows(MulticloudDbException.class,
                    () -> client.upsert(ADDRESS, KEY, Map.of("body", "x".repeat(409600))));
            assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, failure.error().category());
            assertFalse(failure.error().retryable());
            assertEquals(413, failure.error().statusCode());
            assertEquals(nativeSizeFailure.getMessage(), failure.getMessage());
            assertEquals(nativeSizeFailure.getMessage(), failure.error().message());
            assertSame(nativeSizeFailure, failure.getCause());
            assertEquals(ProviderId.COSMOS, failure.error().provider());
            assertEquals("upsert", failure.error().operation());
            assertEquals("cosmos-size-request", failure.error().providerDetails().get("requestId"));
            assertEquals("0", failure.error().providerDetails().get("subStatusCode"));
            assertEquals("2.5", failure.error().providerDetails().get("requestCharge"));
            assertEquals("cosmos-size-request", failure.diagnostics().requestId());
            assertEquals(ProviderId.COSMOS, failure.diagnostics().provider());
            assertEquals("upsert", failure.diagnostics().operation());
            verify(container).upsertItem(any(Map.class), any(PartitionKey.class), any(CosmosItemRequestOptions.class));
            Map<String, Object> raw = new LinkedHashMap<>();
            // These invalid model values must be skipped before conversion, not copied or validated.
            CosmosConstants.SYSTEM_FIELDS.forEach(name -> raw.put(name, new byte[]{1, 2}));
            raw.put("_ts", 123L);
            raw.put("nested", Map.of("_etag", "user-field"));
            when(container.readItem(anyString(), any(PartitionKey.class),
                    any(CosmosItemRequestOptions.class), eq(Map.class))).thenReturn(Mono.just(response));
            when(response.getItem()).thenReturn(raw);
            when(response.getETag()).thenReturn("version");
            ObjectNode before = MAPPER.valueToTree(raw);
            DocumentResult result = client.read(ADDRESS, KEYS.get(0),
                    OperationOptions.builder().includeMetadata(true).build()).result();
            assertEquals(Map.of("nested", Map.of("_etag", "user-field")), result.document());
            assertEquals(Instant.ofEpochSecond(123), result.metadata().lastModified());
            assertEquals("version", result.metadata().version());
            assertNativeTree(before, MAPPER.valueToTree(raw));

            clearInvocations(response);
            assertNull(client.read(ADDRESS, KEY).result().metadata());
            verify(response).getETag(); // Diagnostics retain the token even without document metadata.
            raw.put("_ts", "123");
            when(response.getETag()).thenReturn(null);
            var missingMetadata = client.read(ADDRESS, KEY,
                    OperationOptions.builder().includeMetadata(true).build()).result().metadata();
            assertNull(missingMetadata.version());
            assertNull(missingMetadata.lastModified(), "text timestamps are not coerced into numbers");
            when(response.getItem()).thenReturn(Map.of());
            assertTrue(client.read(ADDRESS, KEY).result().document().isEmpty());
            when(response.getItem()).thenReturn(null);
            clearInvocations(response);
            assertNull(client.read(ADDRESS, KEY, OperationOptions.builder().includeMetadata(true).build()).result());
            verify(response).getETag();

            CosmosException nativeReadFailure = mock(CosmosException.class);
            when(nativeReadFailure.getStatusCode()).thenReturn(404);
            when(container.readItem(anyString(), any(PartitionKey.class),
                    any(CosmosItemRequestOptions.class), eq(Map.class))).thenReturn(Mono.error(nativeReadFailure));
            assertNull(client.read(ADDRESS, KEY).result());
            when(nativeReadFailure.getStatusCode()).thenReturn(503);
            when(nativeReadFailure.getMessage()).thenReturn("Service unavailable");
            when(nativeReadFailure.getActivityId()).thenReturn("read-request");
            clearInvocations(container);
            var readFailure = assertThrows(MulticloudDbException.class, () -> client.read(ADDRESS, KEY).result());
            assertEquals(MulticloudDbErrorCategory.TRANSIENT_FAILURE, readFailure.error().category());
            assertEquals(OperationNames.READ, readFailure.error().operation());
            assertEquals(503, readFailure.error().statusCode());
            assertTrue(readFailure.error().retryable());
            assertSame(nativeReadFailure, readFailure.getCause());
            assertEquals("read-request", readFailure.diagnostics().requestId());
            verify(container).readItem(eq(KEY.sortKey()), eq(new PartitionKey(KEY.partitionKey())),
                    any(CosmosItemRequestOptions.class), eq(Map.class));
        }
    }

    private static void assertNativeTree(JsonNode expected, JsonNode actual) {
        assertEquals(expected.getClass(), actual.getClass());
        assertEquals(expected, actual);
        if (expected.isNumber()) {
            assertEquals(expected.numberValue().getClass(), actual.numberValue().getClass());
            assertEquals(expected.numberValue().toString(), actual.numberValue().toString());
        } else if (expected.isObject()) {
            assertEquals(toNames(expected), toNames(actual));
            expected.fields().forEachRemaining(field -> assertNativeTree(field.getValue(), actual.get(field.getKey())));
        } else if (expected.isArray()) {
            for (int i = 0; i < expected.size(); i++) assertNativeTree(expected.get(i), actual.get(i));
        }
    }

    private static List<String> toNames(JsonNode node) {
        var names = new ArrayList<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static final class PlainCustomerMapping {
        public record Customer(String name, int quantity) {}

        public Map<String, Object> toMap(Customer customer) {
            return Map.of("customer_name", customer.name(), "quantity", customer.quantity());
        }

        public Customer fromMap(Map<String, Object> document) {
            if (!(document.get("customer_name") instanceof String name)
                    || !(document.get("quantity") instanceof Number quantity)) {
                throw new IllegalArgumentException("Invalid customer fields.");
            }
            return new Customer(name, new BigDecimal(quantity.toString()).intValueExact());
        }
    }
}
