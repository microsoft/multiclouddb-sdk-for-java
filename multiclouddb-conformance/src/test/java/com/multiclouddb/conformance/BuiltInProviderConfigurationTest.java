// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import com.azure.cosmos.CosmosAsyncClient;
import com.azure.cosmos.CosmosClientBuilder;
import com.google.cloud.spanner.DatabaseId;
import com.google.cloud.spanner.Spanner;
import com.google.cloud.spanner.SpannerOptions;
import com.multiclouddb.api.MulticloudDbClientConfig;
import com.multiclouddb.api.MulticloudDbClientFactory;
import com.multiclouddb.api.ProviderId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClientBuilder;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BuiltInProviderConfigurationTest {
    private static final String CONNECTION = "connection";
    private static final String AUTH = "auth";
    private static final String PRIVATE_VALUE = "value-not-for-error-messages";

    @Test
    void cosmosRejectsTyposAndMisplacedCredentialsBeforeBuildingTheClient() throws Exception {
        var connection = Map.of("endpoint", "https://example.documents.azure.com:443/", "key", "dGVzdA==",
                "tenantId", "tenant", "consistencyLevel", "EVENTUAL");
        var sdk = mock(CosmosAsyncClient.class);
        try (var builders = mockConstruction(CosmosClientBuilder.class, withSettings().defaultAnswer(RETURNS_SELF),
                (builder, context) -> when(builder.buildAsyncClient()).thenReturn(sdk))) {
            assertRejected(config(ProviderId.COSMOS, connection), CONNECTION, "consistencyLevell",
                    "endpoint", "key", "tenantId", "consistencyLevel");
            assertRejected(config(ProviderId.COSMOS, connection), AUTH, "key", "none");
            assertTrue(builders.constructed().isEmpty());
            assertAccepted(config(ProviderId.COSMOS, connection));
        }
    }

    @Test
    void dynamoKeepsConnectionAndAuthKeysSeparate() throws Exception {
        var connection = Map.of("region", "us-east-1", "endpoint", "http://localhost:8000");
        var sdk = mock(DynamoDbClient.class);
        var builder = mock(DynamoDbClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(sdk);
        try (var clients = mockStatic(DynamoDbClient.class)) {
            clients.when(DynamoDbClient::builder).thenReturn(builder);
            assertRejected(config(ProviderId.DYNAMO, connection), CONNECTION, "accessKeyId", "region", "endpoint");
            assertRejected(config(ProviderId.DYNAMO, connection), AUTH, "secretAccessKye",
                    "accessKeyId", "secretAccessKey");
            clients.verifyNoInteractions();
            assertAccepted(config(ProviderId.DYNAMO, connection)
                    .auth("accessKeyId", "test").auth("secretAccessKey", "test"));
        }
    }

    @Test
    void spannerAcceptsOnlyDocumentedKeysAndNonblankCollectionOverrides() throws Exception {
        var connection = Map.of("projectId", "project", "instanceId", "instance", "databaseId", "database",
                "emulatorHost", "localhost:9010", "changeStream.orders", "orders_changes");
        var sdk = mock(Spanner.class);
        var builder = spannerBuilder(sdk);
        try (var nativeOptions = mockStatic(SpannerOptions.class)) {
            nativeOptions.when(SpannerOptions::newBuilder).thenReturn(builder);
            for (String invalid : List.of("ProjectId", "changeStreams.orders", "changeStream.", "changeStream.  ")) {
                assertRejected(config(ProviderId.SPANNER, connection), CONNECTION, invalid,
                        "projectId", "instanceId", "databaseId", "emulatorHost", "changeStream.<collection>");
            }
            assertRejected(config(ProviderId.SPANNER, connection), AUTH, "credentials", "none");
            nativeOptions.verifyNoInteractions();
            assertAccepted(config(ProviderId.SPANNER, connection));
        }
    }

    @Test
    @DisabledIfEnvironmentVariable(named = "SPANNER_EMULATOR_HOST", matches = ".*\\S.*")
    void spannerRejectsMissingOrBlankLiveProjectBeforeBuildingTheClient() {
        var connection = Map.of("instanceId", "instance", "databaseId", "database");
        try (var nativeOptions = mockStatic(SpannerOptions.class)) {
            var sdkBuilder = spannerBuilder(mock(Spanner.class));
            nativeOptions.when(SpannerOptions::newBuilder).thenReturn(sdkBuilder);
            for (var builder : List.of(
                    config(ProviderId.SPANNER, connection),
                    config(ProviderId.SPANNER, connection).connection("projectId", ""),
                    config(ProviderId.SPANNER, connection).connection("projectId", "  "),
                    config(ProviderId.SPANNER, connection).connection("emulatorHost", "  "))) {
                var error = assertThrows(IllegalArgumentException.class, () -> assertAccepted(builder));
                assertTrue(error.getMessage().contains("connection.projectId"));
            }
            nativeOptions.verifyNoInteractions();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SPANNER_EMULATOR_HOST", matches = ".*\\S.*")
    void spannerKeepsTheDefaultProjectForTheSdkEmulatorEnvironmentVariable() throws Exception {
        assertSpannerProject(null, null, "test-project");
    }

    @ParameterizedTest
    @CsvSource({
            "live-project, , live-project",
            ", localhost:9010, test-project",
            "'  ', localhost:9010, test-project",
            "local-project, localhost:9010, local-project"
    })
    void spannerUsesTheResolvedProjectForTheClientAndDatabase(
            String projectId, String emulatorHost, String expectedProject) throws Exception {
        assertSpannerProject(projectId, emulatorHost, expectedProject);
    }

    private static void assertSpannerProject(String projectId, String emulatorHost, String expectedProject)
            throws Exception {
        var config = config(ProviderId.SPANNER, Map.of("instanceId", "instance", "databaseId", "database"));
        if (projectId != null) {
            config.connection("projectId", projectId);
        }
        if (emulatorHost != null) {
            config.connection("emulatorHost", emulatorHost);
        }

        var sdk = mock(Spanner.class);
        var builder = spannerBuilder(sdk);
        try (var nativeOptions = mockStatic(SpannerOptions.class)) {
            nativeOptions.when(SpannerOptions::newBuilder).thenReturn(builder);
            assertAccepted(config);
            verify(builder).setProjectId(expectedProject);
            if (emulatorHost != null) {
                verify(builder).setEmulatorHost(emulatorHost);
            } else {
                verify(builder, never()).setEmulatorHost(anyString());
            }
            verify(sdk).getDatabaseClient(DatabaseId.of(expectedProject, "instance", "database"));
        }
    }

    private static SpannerOptions.Builder spannerBuilder(Spanner sdk) {
        var builder = mock(SpannerOptions.Builder.class, RETURNS_SELF);
        var options = mock(SpannerOptions.class);
        when(builder.build()).thenReturn(options);
        when(options.getService()).thenReturn(sdk);
        return builder;
    }

    private static MulticloudDbClientConfig.Builder config(ProviderId provider, Map<String, String> connection) {
        return MulticloudDbClientConfig.builder().provider(provider).connection(connection);
    }

    private static void assertAccepted(MulticloudDbClientConfig.Builder builder) throws Exception {
        var config = builder.build();
        try (var client = MulticloudDbClientFactory.create(config)) {
            assertEquals(config.provider(), client.providerId());
        }
    }

    private static void assertRejected(MulticloudDbClientConfig.Builder builder, String section, String key,
                                       String... supportedKeys) {
        if (AUTH.equals(section)) {
            builder.auth(key, PRIVATE_VALUE);
        } else {
            builder.connection(key, PRIVATE_VALUE);
        }
        String message = assertThrows(IllegalArgumentException.class, () -> assertAccepted(builder)).getMessage();
        String[] parts = message.split("Supported keys: ", 2);
        assertEquals(2, parts.length, message);
        assertTrue(parts[0].contains(section), message);
        assertTrue(parts[0].contains("[" + key + "]"), message);
        for (String supported : supportedKeys) {
            assertTrue(parts[1].contains(supported), message);
        }
        assertFalse(message.contains(PRIVATE_VALUE), message);
    }
}
