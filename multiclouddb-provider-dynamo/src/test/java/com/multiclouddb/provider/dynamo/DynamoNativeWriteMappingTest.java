// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.dynamo;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.multiclouddb.api.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.MockedStatic;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClientBuilder;
import software.amazon.awssdk.services.dynamodb.model.*;
import software.amazon.awssdk.services.dynamodb.streams.DynamoDbStreamsClient;
import software.amazon.awssdk.services.dynamodb.streams.DynamoDbStreamsClientBuilder;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Dynamo-native request checks with mocked SDK calls and package-local mapper access. */
class DynamoNativeWriteMappingTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("database", "documents");
    private static final List<MulticloudDbKey> KEYS = List.of(
            MulticloudDbKey.of("tenant", "record"), MulticloudDbKey.of("tenant"));
    private static final List<OperationOptions> OPTIONS = List.of(
            OperationOptions.defaults(), OperationOptions.builder().ttlSeconds(120).build());

    @Test
    void timedRequestSetsOnlyTheAwsTotalCallTimer() throws Exception {
        var sdk = mock(DynamoDbClient.class);
        var builder = mock(DynamoDbClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(sdk);
        when(sdk.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().build());
        var budget = Duration.ofSeconds(2);
        try (var factories = mockStatic(DynamoDbClient.class)) {
            factories.when(DynamoDbClient::builder).thenReturn(builder);
            try (var client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                    .provider(ProviderId.DYNAMO).build())) {
                client.read(ADDRESS, KEYS.get(0), OperationOptions.withTimeout(budget));
                client.read(ADDRESS, KEYS.get(0));
                var requests = org.mockito.ArgumentCaptor.forClass(GetItemRequest.class);
                verify(sdk, times(2)).getItem(requests.capture());
                var timed = requests.getAllValues().get(0).overrideConfiguration().orElseThrow();
                var total = timed.apiCallTimeout().orElseThrow();
                assertTrue(total.compareTo(Duration.ZERO) > 0 && total.compareTo(budget) <= 0);
                assertTrue(timed.apiCallAttemptTimeout().isEmpty());
                assertTrue(requests.getValue().overrideConfiguration().isEmpty());
            }
        }
    }

    @Test
    void missingUpdateRetainsHttpHeaderIdInDiagnostics() {
        var sdk = mock(DynamoDbClient.class);
        var http = software.amazon.awssdk.http.SdkHttpResponse.builder().statusCode(400)
                .putHeader(DynamoConstants.HEADER_REQUEST_ID, "update-header-id").build();
        var nativeError = ConditionalCheckFailedException.builder().statusCode(400).requestId("UNKNOWN")
                .message("missing item").awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder()
                        .errorCode("ConditionalCheckFailedException").sdkHttpResponse(http).build()).build();
        when(sdk.updateItem(any(UpdateItemRequest.class))).thenThrow(nativeError);
        var client = new DynamoProviderClient(sdk);
        var failure = assertThrows(MulticloudDbException.class,
                () -> client.update(ADDRESS, KEYS.get(0), Map.of("name", "Ada"), OperationOptions.defaults()));
        assertEquals(MulticloudDbErrorCategory.NOT_FOUND, failure.error().category());
        assertSame(nativeError, failure.getCause());
        assertEquals("update-header-id", failure.diagnostics().requestId());
        assertEquals(400, failure.diagnostics().statusCode());
        assertEquals(StatusCodeDomain.HTTP, failure.diagnostics().statusCodeDomain());
        assertNull(failure.diagnostics().consumption());
        verify(sdk).updateItem(any(UpdateItemRequest.class));
    }

    @ParameterizedTest
    @CsvSource({"0, true", "2.5, true", "-1, false", "NaN, false", "Infinity, false", "-Infinity, false"})
    void pointResponsesDistinguishUnavailableCapacityFromValidAmounts(double amount, boolean validAmount) throws Exception {
        var sdk = mock(DynamoDbClient.class);
        var streams = mock(DynamoDbStreamsClient.class);
        var builder = mock(DynamoDbClientBuilder.class, RETURNS_SELF);
        var streamBuilder = mock(DynamoDbStreamsClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(sdk);
        when(streamBuilder.build()).thenReturn(streams);
        var capacity = ConsumedCapacity.builder().capacityUnits(amount).build();
        var metadata = software.amazon.awssdk.awscore.DefaultAwsResponseMetadata.create(Map.of("AWS_REQUEST_ID", "request"));
        var http = software.amazon.awssdk.http.SdkHttpResponse.builder().statusCode(200).build();
        var put = PutItemResponse.builder().consumedCapacity(capacity);
        put.responseMetadata(metadata);
        put.sdkHttpResponse(http);
        var update = UpdateItemResponse.builder().consumedCapacity(capacity);
        update.responseMetadata(metadata);
        update.sdkHttpResponse(http);
        var get = GetItemResponse.builder().consumedCapacity(capacity);
        get.responseMetadata(metadata);
        get.sdkHttpResponse(http);
        var absentItem = get.build();
        var delete = DeleteItemResponse.builder();
        delete.sdkHttpResponse(http);
        when(sdk.putItem(any(PutItemRequest.class))).thenReturn(put.build());
        when(sdk.updateItem(any(UpdateItemRequest.class))).thenReturn(update.build());
        when(sdk.getItem(any(GetItemRequest.class)))
                .thenReturn(get.item(Map.of("value", AttributeValue.fromN("1"))).build())
                .thenReturn(get.item(Map.of()).build())
                .thenReturn(absentItem);
        when(sdk.deleteItem(any(DeleteItemRequest.class))).thenReturn(delete.build());
        try (MockedStatic<DynamoDbClient> clients = mockStatic(DynamoDbClient.class);
             MockedStatic<DynamoDbStreamsClient> streamClients = mockStatic(DynamoDbStreamsClient.class)) {
            clients.when(DynamoDbClient::builder).thenReturn(builder);
            streamClients.when(DynamoDbStreamsClient::builder).thenReturn(streamBuilder);
            try (MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                    .provider(ProviderId.DYNAMO).connection(Map.of("region", "us-east-1")).build())) {
                for (var result : List.of(client.create(ADDRESS, KEYS.get(0), Map.of()),
                        client.update(ADDRESS, KEYS.get(0), Map.of("value", 1)), client.upsert(ADDRESS, KEYS.get(0), Map.of()))) {
                    var diag = result.diagnostics();
                    assertEquals(200, diag.statusCode());
                    assertEquals(StatusCodeDomain.HTTP, diag.statusCodeDomain());
                    assertEquals("request", diag.requestId());
                    assertEquals(OperationOutcome.SUCCESS, diag.outcome());
                    assertConsumption(diag, amount, validAmount);
                }
                var read = client.read(ADDRESS, KEYS.get(0));
                assertEquals(Map.of("value", 1), read.result().document());
                assertEquals(OperationOutcome.SUCCESS, read.diagnostics().outcome());
                assertConsumption(read.diagnostics(), amount, validAmount);
                var missing = client.read(ADDRESS, KEYS.get(0));
                assertNull(missing.result());
                assertEquals(OperationOutcome.NOT_FOUND, missing.diagnostics().outcome());
                assertConsumption(missing.diagnostics(), amount, validAmount);
                var absent = client.read(ADDRESS, KEYS.get(0));
                assertNull(absent.result());
                assertEquals(OperationOutcome.NOT_FOUND, absent.diagnostics().outcome());
                assertConsumption(absent.diagnostics(), amount, validAmount);
                var deleted = client.delete(ADDRESS, KEYS.get(0));
                assertEquals(OperationOutcome.SUCCESS, deleted.diagnostics().outcome());
                assertNull(deleted.diagnostics().consumption());
                assertNull(deleted.diagnostics().requestId());
                verify(sdk, times(2)).putItem(any(PutItemRequest.class));
                verify(sdk).updateItem(any(UpdateItemRequest.class));
                verify(sdk, times(3)).getItem(any(GetItemRequest.class));
                verify(sdk).deleteItem(any(DeleteItemRequest.class));
                verifyNoMoreInteractions(sdk);
            }
        }
    }

    private static void assertConsumption(OperationDiagnostics diagnostics, double amount, boolean validAmount) {
        if (validAmount) {
            assertNotNull(diagnostics.consumption());
            assertEquals(amount, diagnostics.consumption().amount());
            assertEquals(ResourceConsumption.Unit.DYNAMODB_CAPACITY_UNIT, diagnostics.consumption().unit());
            assertEquals(ResourceConsumption.Coverage.UNKNOWN, diagnostics.consumption().coverage());
        } else {
            assertNull(diagnostics.consumption());
        }
    }

    @Test
    void invalidCapacityEmitsWarning() {
        Logger logger = (Logger) LoggerFactory.getLogger(DynamoDiagnosticsMapper.class);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.WARN);
        try {
            for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
                appender.list.clear();
                var capacity = ConsumedCapacity.builder().capacityUnits(invalid).build();
                assertNull(DynamoDiagnosticsMapper.from(PutItemResponse.builder().build(),
                        OperationNames.CREATE, capacity).consumption());
                assertEquals(1, appender.list.size());
                assertEquals(Level.WARN, appender.list.get(0).getLevel());
                assertTrue(appender.list.get(0).getFormattedMessage().contains("invalid consumed capacity op=create"));
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(originalLevel);
        }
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

    private static void write(MulticloudDbClient client, String operation, MulticloudDbKey key,
                              Map<String, Object> document, OperationOptions options) {
        switch (operation) {
            case "create" -> client.create(ADDRESS, key, document, options);
            case "upsert" -> client.upsert(ADDRESS, key, document, options);
            default -> throw new AssertionError(operation);
        }
    }

    @Test
    void dynamoFullWriteOperationsMatchLegacyNativeRequests() throws Exception {
        DynamoDbClient sdk = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        DynamoDbClientBuilder builder = mock(DynamoDbClientBuilder.class, RETURNS_SELF);
        DynamoDbStreamsClientBuilder streamBuilder = mock(DynamoDbStreamsClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(sdk);
        when(streamBuilder.build()).thenReturn(streams);
        PutItemResponse response = mock(PutItemResponse.class);
        when(response.responseMetadata()).thenReturn(mock(DynamoDbResponseMetadata.class));
        when(sdk.putItem(any(PutItemRequest.class))).thenReturn(response);
        try (MockedStatic<DynamoDbClient> clients = mockStatic(DynamoDbClient.class);
             MockedStatic<DynamoDbStreamsClient> streamClients = mockStatic(DynamoDbStreamsClient.class)) {
            clients.when(DynamoDbClient::builder).thenReturn(builder);
            streamClients.when(DynamoDbStreamsClient::builder).thenReturn(streamBuilder);
            try (MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                    .provider(ProviderId.DYNAMO).connection(Map.of("region", "us-east-1")).build())) {
                for (Map<String, Object> input : fixtures()) {
                    Map<String, Object> before = new LinkedHashMap<>(input);
                    for (var key : KEYS) for (var options : OPTIONS) {
                        for (String op : List.of("create", "upsert")) {
                            clearInvocations(sdk);
                            long start = Instant.now().getEpochSecond();
                            write(client, op, key, input, options);
                            long end = Instant.now().getEpochSecond();
                            var captor = org.mockito.ArgumentCaptor.forClass(PutItemRequest.class);
                            verify(sdk).putItem(captor.capture());
                            verifyNoMoreInteractions(sdk);
                            PutItemRequest actual = captor.getValue();
                            if (input.containsKey("n0")) {
                                Map.of("n2", "-9007199254740991", "n3", "9007199254740991",
                                        "n4", "0.1", "n5", "-0.0", "n7", "1.0E-130",
                                        "n9", "9.007199254740991E15").forEach((field, token) -> {
                                            assertEquals(token, actual.item().get(field).n());
                                            assertEquals(token,
                                                    actual.item().get("nested").l().get(0).m().get(field).n());
                                        });
                            }
                            if (input.containsKey("deep")) {
                                assertEquals(input.get("deep"),
                                        DynamoItemMapper.attributeMapToMap(actual.item()).get("deep"));
                                assertTrue(nativeDepth(actual.item().get("deep")) == 31
                                        || nativeDepth(actual.item().get("deep")) == 32);
                                assertEquals(documentDepth(input.get("deep")),
                                        nativeDepth(actual.item().get("deep")));
                            }
                            // Native envelope and operation policy are checked independently of the mapper.
                            var expectedItem = DynamoItemMapper.mapToAttributeMap(before);
                            expectedItem.put("partitionKey", AttributeValue.fromS(key.partitionKey()));
                            expectedItem.put("sortKey", AttributeValue.fromS(
                                    key.sortKey() == null ? key.partitionKey() : key.sortKey()));
                            if (options.ttlSeconds() != null) {
                                long expiry = Long.parseLong(actual.item().get("ttlExpiry").n());
                                assertTrue(expiry >= start + 120 && expiry <= end + 120);
                                expectedItem.put("ttlExpiry", AttributeValue.fromN(Long.toString(expiry)));
                            }
                            assertEquals(PutItemRequest.builder().tableName("database__documents")
                                    .item(expectedItem).returnConsumedCapacity(ReturnConsumedCapacity.TOTAL)
                                    .conditionExpression(switch (op) {
                                        case "create" -> "attribute_not_exists(partitionKey)";
                                        default -> null;
                                    }).build(), actual);
                            assertEquals(before, new LinkedHashMap<>(input));
                        }
                    }
                }
            }
        }
    }

    @Test
    void updateUsesOneConditionalAliasedRequestAndNormalizesNativeFailures() throws Exception {
        DynamoDbClient sdk = mock(DynamoDbClient.class);
        DynamoDbClientBuilder builder = mock(DynamoDbClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(sdk);
        UpdateItemResponse response = mock(UpdateItemResponse.class);
        when(response.responseMetadata()).thenReturn(mock(DynamoDbResponseMetadata.class));
        when(sdk.updateItem(any(UpdateItemRequest.class))).thenReturn(response);
        try (MockedStatic<DynamoDbClient> clients = mockStatic(DynamoDbClient.class)) {
            clients.when(DynamoDbClient::builder).thenReturn(builder);
            try (MulticloudDbClient client = MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                    .provider(ProviderId.DYNAMO).connection(Map.of("region", "us-east-1")).build())) {
                var fields = new LinkedHashMap<String, Object>();
                fields.put("z", List.of(Map.of("n", 1E-130)));
                fields.put("a/b~c", Map.of("kept", true));
                fields.put("a.b", null);
                fields.put("size", -9_007_199_254_740_991L);
                var before = new LinkedHashMap<>(fields);
                for (var key : KEYS) {
                    clearInvocations(sdk);
                    client.update(ADDRESS, key, fields);
                    var captor = org.mockito.ArgumentCaptor.forClass(UpdateItemRequest.class);
                    verify(sdk).updateItem(captor.capture());
                    verifyNoMoreInteractions(sdk);
                    var request = captor.getValue();
                    assertEquals(ReturnConsumedCapacity.TOTAL, request.returnConsumedCapacity());
                    assertEquals("SET #f0 = :v0, #f1 = :v1, #f2 = :v2, #f3 = :v3",
                            request.updateExpression());
                    assertEquals("attribute_exists(#pk)", request.conditionExpression());
                    assertEquals(Map.of("#f0", "a.b", "#f1", "a/b~c", "#f2", "size",
                            "#f3", "z", "#pk", "partitionKey"), request.expressionAttributeNames());
                    assertEquals(Map.of(":v0", AttributeValue.fromNul(true),
                            ":v1", AttributeValue.fromM(Map.of("kept", AttributeValue.fromBool(true))),
                            ":v2", AttributeValue.fromN("-9007199254740991"),
                            ":v3", AttributeValue.fromL(List.of(AttributeValue.fromM(
                                    Map.of("n", AttributeValue.fromN("1.0E-130")))))),
                            request.expressionAttributeValues());
                    assertEquals(Map.of("partitionKey", AttributeValue.fromS(key.partitionKey()),
                            "sortKey", AttributeValue.fromS(
                                    key.sortKey() == null ? key.partitionKey() : key.sortKey())), request.key());
                    assertEquals(before, fields);
                }
                for (DynamoDbException nativeError : List.of(
                        nativeFailure(400, true), nativeFailure(400, false), nativeFailure(503, false))) {
                    clearInvocations(sdk);
                    doThrow(nativeError).when(sdk).updateItem(any(UpdateItemRequest.class));
                    var failure = assertThrows(MulticloudDbException.class,
                            () -> client.update(ADDRESS, KEYS.get(0), fields));
                    assertEquals(nativeError instanceof ConditionalCheckFailedException
                                    ? MulticloudDbErrorCategory.NOT_FOUND : nativeError.statusCode() == 400
                                    ? MulticloudDbErrorCategory.INVALID_REQUEST : MulticloudDbErrorCategory.TRANSIENT_FAILURE,
                            failure.error().category());
                    assertEquals(nativeError.statusCode() == 503, failure.error().retryable());
                    assertEquals("update", failure.error().operation());
                    assertEquals(nativeError.statusCode(), failure.diagnostics().statusCode());
                    assertEquals(StatusCodeDomain.HTTP, failure.diagnostics().statusCodeDomain());
                    assertEquals(OperationOutcome.FAILURE, failure.diagnostics().outcome());
                    assertSame(nativeError, failure.getCause());
                    verify(sdk).updateItem(any(UpdateItemRequest.class));
                    verifyNoMoreInteractions(sdk);
                }
            }
        }
    }

    private static DynamoDbException nativeFailure(int status, boolean missing) {
        DynamoDbException error = missing
                ? mock(ConditionalCheckFailedException.class) : mock(DynamoDbException.class);
        when(error.statusCode()).thenReturn(status);
        when(error.getMessage()).thenReturn("native failure");
        return error;
    }

    private static int nativeDepth(AttributeValue value) {
        if (value.type() == AttributeValue.Type.M) {
            return 1 + value.m().values().stream().mapToInt(DynamoNativeWriteMappingTest::nativeDepth).max().orElse(0);
        }
        if (value.type() == AttributeValue.Type.L) {
            return 1 + value.l().stream().mapToInt(DynamoNativeWriteMappingTest::nativeDepth).max().orElse(0);
        }
        return 0;
    }

    private static int documentDepth(Object value) {
        if (value instanceof Map<?, ?> map) {
            return 1 + map.values().stream().mapToInt(DynamoNativeWriteMappingTest::documentDepth).max().orElse(0);
        }
        if (value instanceof List<?> list) {
            return 1 + list.stream().mapToInt(DynamoNativeWriteMappingTest::documentDepth).max().orElse(0);
        }
        return 0;
    }
}
