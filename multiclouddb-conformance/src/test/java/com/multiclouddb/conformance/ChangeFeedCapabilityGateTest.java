// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import com.azure.cosmos.CosmosClient;
import com.azure.cosmos.CosmosClientBuilder;
import com.azure.cosmos.CosmosDatabase;
import com.azure.cosmos.models.CosmosContainerProperties;
import com.google.cloud.spanner.*;
import com.multiclouddb.api.*;
import com.multiclouddb.api.changefeed.ChangeFeedConfig;
import com.multiclouddb.api.changefeed.ChangeFeedCursor;
import com.multiclouddb.provider.cosmos.CosmosProviderClient;
import com.multiclouddb.provider.dynamo.DynamoProviderClient;
import com.multiclouddb.provider.spanner.SpannerProviderClient;
import com.multiclouddb.spi.MulticloudDbProviderClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClientBuilder;
import software.amazon.awssdk.services.dynamodb.streams.DynamoDbStreamsClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ChangeFeedCapabilityGateTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("db", "items");

    @Test
    void cosmosGatesPublicAndSpiCallsWithoutFeedProvisioning() throws Exception {
        var sdk = mock(CosmosClient.class);
        var database = mock(CosmosDatabase.class);
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS)
                .connection(Map.of("endpoint", "https://example.documents.azure.com:443/", "key", "dGVzdA=="))
                .build();
        try (var builders = mockConstruction(CosmosClientBuilder.class,
                withSettings().defaultAnswer(RETURNS_SELF),
                (builder, context) -> when(builder.buildClient()).thenReturn(sdk));
             var provider = new CosmosProviderClient(config);
             var client = MulticloudDbClientFactory.create(config)) {
            assertFeedGated(provider, client);
            verifyNoInteractions(sdk, database);
            when(sdk.getDatabase(ADDRESS.database())).thenReturn(database);
            provider.ensureContainer(ADDRESS);
            var properties = org.mockito.ArgumentCaptor.forClass(CosmosContainerProperties.class);
            verify(database).createContainerIfNotExists(properties.capture());
            assertEquals(Duration.ZERO, properties.getValue().getChangeFeedPolicy()
                    .getRetentionDurationForAllVersionsAndDeletesPolicy());
            verifyNoMoreInteractions(database);
        }
    }

    @Test
    void dynamoGatesPublicAndSpiCallsWithoutCreatingStreamsClient() throws Exception {
        var sdk = mock(DynamoDbClient.class);
        var builder = mock(DynamoDbClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(sdk);
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.DYNAMO)
                .connection(Map.of("region", "us-east-1")).build();
        try (var clients = mockStatic(DynamoDbClient.class);
             var streams = mockStatic(DynamoDbStreamsClient.class)) {
            clients.when(DynamoDbClient::builder).thenReturn(builder);
            try (var provider = new DynamoProviderClient(config);
                 var client = MulticloudDbClientFactory.create(config)) {
                assertFeedGated(provider, client);
                verifyNoInteractions(sdk);
                streams.verifyNoInteractions();
            }
            streams.verifyNoInteractions();
        }
    }

    @Test
    void spannerGatesPublicAndSpiCallsWithoutCreatingChangeStream() throws Exception {
        var sdk = mock(Spanner.class);
        var database = mock(DatabaseClient.class);
        var context = mock(ReadContext.class);
        var rows = mock(ResultSet.class);
        var builder = mock(SpannerOptions.Builder.class, RETURNS_SELF);
        var options = mock(SpannerOptions.class);
        when(builder.build()).thenReturn(options);
        when(options.getService()).thenReturn(sdk);
        when(sdk.getDatabaseClient(any(DatabaseId.class))).thenReturn(database);
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.SPANNER)
                .connection(Map.of("projectId", "test", "instanceId", "instance", "databaseId", "db")).build();
        try (var nativeOptions = mockStatic(SpannerOptions.class)) {
            nativeOptions.when(SpannerOptions::newBuilder).thenReturn(builder);
            try (var provider = new SpannerProviderClient(config);
                 var client = MulticloudDbClientFactory.create(config)) {
                assertFeedGated(provider, client);
                verify(sdk, times(2)).getDatabaseClient(any(DatabaseId.class));
                verifyNoMoreInteractions(sdk);
                verifyNoInteractions(database);
                when(database.singleUse()).thenReturn(context);
                when(context.executeQuery(any(Statement.class))).thenReturn(rows);
                provider.ensureContainer(ADDRESS);
                verify(sdk, never()).getDatabaseAdminClient();
                verify(context).executeQuery(any(Statement.class));
                verifyNoMoreInteractions(context);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"cosmos", "dynamo", "spanner"})
    void extendedRetentionFailsBeforeNativeClientConstruction(String id) {
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.fromId(id))
                .changeFeed(ChangeFeedConfig.builder().extendedRetention(Duration.ofDays(2)).build()).build();
        Executable direct = switch (id) {
            case "cosmos" -> () -> new CosmosProviderClient(config);
            case "dynamo" -> () -> new DynamoProviderClient(config);
            case "spanner" -> () -> new SpannerProviderClient(config);
            default -> throw new IllegalArgumentException(id);
        };
        for (Executable create : List.<Executable>of(direct, () -> MulticloudDbClientFactory.create(config))) {
            var failure = assertThrows(MulticloudDbException.class, create);
            assertEquals(MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY, failure.error().category());
            assertEquals(config.provider(), failure.error().provider());
            assertEquals("create", failure.error().operation());
            assertEquals("extended_retention_unavailable", failure.error().providerDetails().get("reason"));
            assertEquals(Capability.EXTENDED_CHANGE_FEED_HISTORY,
                    failure.error().providerDetails().get("capability"));
            assertEquals("PT48H", failure.error().providerDetails().get("requestedRetention"));
        }
    }

    private static void assertFeedGated(MulticloudDbProviderClient provider, MulticloudDbClient client) {
        for (CapabilitySet capabilities : List.of(provider.capabilities(), client.capabilities())) {
            assertFalse(capabilities.isSupported(Capability.CHANGE_FEED));
            assertFalse(capabilities.isSupported(Capability.EXTENDED_CHANGE_FEED_HISTORY));
        }
        var cursor = ChangeFeedCursor.now();
        assertUnsupported(() -> provider.listCursors(ADDRESS), provider.providerId(), OperationNames.LIST_CURSORS);
        assertUnsupported(() -> provider.readChanges(ADDRESS, cursor, OperationOptions.defaults()),
                provider.providerId(), OperationNames.READ_CHANGES);
        var discovery = assertUnsupported(() -> client.listCursors(ADDRESS),
                client.providerId(), OperationNames.LIST_CURSORS);
        assertEquals(OperationOutcome.FAILURE, discovery.diagnostics().outcome());
        var read = assertUnsupported(() -> client.readChanges(ADDRESS, cursor),
                client.providerId(), OperationNames.READ_CHANGES);
        assertEquals(OperationOutcome.FAILURE, read.diagnostics().outcome());
        assertUnsupported(() -> client.readChanges(ADDRESS, cursor, OperationOptions.defaults()),
                client.providerId(), OperationNames.READ_CHANGES);
    }

    private static MulticloudDbException assertUnsupported(Executable call, ProviderId provider, String operation) {
        var failure = assertThrows(MulticloudDbException.class, call);
        assertEquals(MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY, failure.error().category());
        assertEquals(provider, failure.error().provider());
        assertEquals(operation, failure.error().operation());
        assertEquals(Capability.CHANGE_FEED, failure.error().providerDetails().get("capability"));
        return failure;
    }
}
