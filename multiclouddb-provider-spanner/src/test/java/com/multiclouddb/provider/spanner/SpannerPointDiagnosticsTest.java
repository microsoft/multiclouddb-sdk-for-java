// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.spanner;

import com.google.cloud.spanner.*;
import com.multiclouddb.api.*;
import com.multiclouddb.api.changefeed.ChangeFeedConfig;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.Map;
import java.util.List;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SpannerPointDiagnosticsTest {
    @Test
    void queryResponsesRetainPaginationAndLeaveNativeSuccessMetadataUnavailable() throws Exception {
        var sdk = mock(Spanner.class);
        var database = mock(DatabaseClient.class);
        var context = mock(ReadContext.class);
        var builder = mock(SpannerOptions.Builder.class, RETURNS_SELF);
        var options = mock(SpannerOptions.class);
        when(builder.build()).thenReturn(options);
        when(options.getService()).thenReturn(sdk);
        when(sdk.getDatabaseClient(any(DatabaseId.class))).thenReturn(database);
        when(database.singleUse()).thenReturn(context);
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.SPANNER)
                .connection(Map.of("projectId", "test", "instanceId", "instance", "databaseId", "db")).build();
        var address = new ResourceAddress("db", "items");
        var row = Struct.newBuilder().set("name").to("Ada").build();
        var token = SpannerContinuationToken.encode(3);
        try (MockedStatic<SpannerOptions> nativeOptions = mockStatic(SpannerOptions.class)) {
            nativeOptions.when(SpannerOptions::newBuilder).thenReturn(builder);
            try (var client = MulticloudDbClientFactory.create(config)) {
                for (var query : List.of(
                        QueryRequest.builder().maxPageSize(1).continuationToken(token).build(),
                        QueryRequest.builder().nativeExpression("SELECT * FROM items")
                                .maxPageSize(1).continuationToken(token).build(),
                        QueryRequest.builder().expression("name = @name").parameter("name", "Ada")
                                .maxPageSize(1).continuationToken(token).build())) {
                    when(context.executeQuery(any(Statement.class)))
                            .thenAnswer(call -> ResultSets.forRows(row.getType(), List.of(row, row)))
                            .thenAnswer(call -> ResultSets.forRows(row.getType(), List.of()));
                    var response = client.query(address, query);
                    assertEquals(List.of(Map.of("name", "Ada")), response.result().items());
                    assertTrue(response.result().hasMore());
                    assertEquals(SpannerContinuationToken.encode(4), response.result().continuationToken());
                    var empty = client.query(address, query);
                    assertTrue(empty.result().items().isEmpty());
                    assertFalse(empty.result().hasMore());
                    for (var result : List.of(response, empty)) {
                        var diagnostics = result.diagnostics();
                        assertEquals(ProviderId.SPANNER, diagnostics.provider());
                        assertEquals(OperationNames.QUERY, diagnostics.operation());
                        assertEquals(OperationOutcome.SUCCESS, diagnostics.outcome());
                        assertEquals(result.result().items().size(), diagnostics.itemCount());
                        assertNotNull(diagnostics.duration());
                        assertNull(diagnostics.statusCode());
                        assertNull(diagnostics.statusCodeDomain());
                        assertNull(diagnostics.requestId());
                        assertNull(diagnostics.consumption());
                    }
                }
                var statements = org.mockito.ArgumentCaptor.forClass(Statement.class);
                verify(context, times(6)).executeQuery(statements.capture());
                assertTrue(statements.getAllValues().stream()
                        .allMatch(statement -> statement.getSql().endsWith(" LIMIT 2 OFFSET 3")));
                verify(database, times(6)).singleUse();
                verifyNoMoreInteractions(database, context);
            }
        }
    }

    @Test
    void managementCapabilityFailureRetainsGrpcDiagnostics() throws Exception {
        Assumptions.assumeTrue(SpannerCapabilities.CAPABILITIES.isSupported(
                Capability.EXTENDED_CHANGE_FEED_HISTORY), "Change Feed is temporarily disabled");
        var sdk = mock(Spanner.class);
        var database = mock(DatabaseClient.class);
        var admin = mock(DatabaseAdminClient.class);
        var context = mock(ReadContext.class);
        var rows = mock(ResultSet.class);
        var builder = mock(SpannerOptions.Builder.class, RETURNS_SELF);
        var options = mock(SpannerOptions.class);
        when(builder.build()).thenReturn(options);
        when(options.getService()).thenReturn(sdk);
        when(sdk.getDatabaseClient(any(DatabaseId.class))).thenReturn(database);
        when(sdk.getDatabaseAdminClient()).thenReturn(admin);
        when(database.singleUse()).thenReturn(context);
        when(context.executeQuery(any(Statement.class))).thenReturn(rows);
        var nativeError = SpannerExceptionFactory.newSpannerException(ErrorCode.INVALID_ARGUMENT,
                "retention_period exceeds maximum");
        when(admin.updateDatabaseDdl(anyString(), anyString(), anyIterable(), isNull())).thenThrow(nativeError);
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.SPANNER)
                .connection(Map.of("projectId", "test", "instanceId", "instance", "databaseId", "db"))
                .changeFeed(ChangeFeedConfig.builder().extendedRetention(Duration.ofDays(2)).build()).build();
        try (MockedStatic<SpannerOptions> nativeOptions = mockStatic(SpannerOptions.class)) {
            nativeOptions.when(SpannerOptions::newBuilder).thenReturn(builder);
            try (var client = MulticloudDbClientFactory.create(config)) {
                var failure = assertThrows(MulticloudDbException.class,
                        () -> client.ensureContainer(new ResourceAddress("db", "items")));
                assertEquals(MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY, failure.error().category());
                assertEquals("retention_exceeds_native_max", failure.error().providerDetails().get("reason"));
                assertSame(nativeError, failure.getCause());
                assertEquals(3, failure.diagnostics().statusCode());
                assertEquals(StatusCodeDomain.GRPC, failure.diagnostics().statusCodeDomain());
                assertEquals(OperationOutcome.FAILURE, failure.diagnostics().outcome());
                assertNull(failure.diagnostics().consumption());
            }
        }
    }

    @Test
    void pointSummaryDoesNotRequireProfilingOrInventNativeSuccessMetadata() throws Exception {
        var sdk = mock(Spanner.class);
        var database = mock(DatabaseClient.class);
        var context = mock(ReadContext.class);
        var rows = mock(ResultSet.class);
        var builder = mock(SpannerOptions.Builder.class, RETURNS_SELF);
        var options = mock(SpannerOptions.class);
        when(builder.build()).thenReturn(options);
        when(options.getService()).thenReturn(sdk);
        when(sdk.getDatabaseClient(any(DatabaseId.class))).thenReturn(database);
        when(database.singleUse()).thenReturn(context);
        when(context.executeQuery(any(Statement.class))).thenReturn(rows);
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.SPANNER)
                .connection(Map.of("projectId", "test", "instanceId", "instance", "databaseId", "db")).build();
        var address = new ResourceAddress("db", "items");
        var key = MulticloudDbKey.of("key");
        try (MockedStatic<SpannerOptions> nativeOptions = mockStatic(SpannerOptions.class)) {
            nativeOptions.when(SpannerOptions::newBuilder).thenReturn(builder);
            try (var client = MulticloudDbClientFactory.create(config)) {
                var write = client.create(address, key, Map.of("value", 1));
                assertEquals(OperationOutcome.SUCCESS, write.diagnostics().outcome());
                assertNull(write.diagnostics().consumption());
                assertNull(write.diagnostics().statusCode());
                assertNull(write.diagnostics().etag());
                var absent = client.read(address, key);
                assertNull(absent.result());
                assertEquals(OperationOutcome.NOT_FOUND, absent.diagnostics().outcome());
                assertNotNull(absent.diagnostics().duration());
                var error = SpannerExceptionFactory.newSpannerException(ErrorCode.UNAVAILABLE, "unavailable");
                when(context.executeQuery(any(Statement.class))).thenThrow(error);
                var failure = assertThrows(MulticloudDbException.class, () -> client.read(address, key));
                assertEquals(14, failure.diagnostics().statusCode());
                assertEquals(StatusCodeDomain.GRPC, failure.diagnostics().statusCodeDomain());
                assertNull(failure.diagnostics().consumption());
                verify(database).write(anyIterable());
                verify(database, times(2)).singleUse();
                verify(context, times(2)).executeQuery(any(Statement.class));
                verify(rows).next();
                verify(rows).close();
                verifyNoMoreInteractions(database, context, rows);
            }
        }
    }
}
