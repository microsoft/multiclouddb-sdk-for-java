// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import com.azure.cosmos.CosmosClientBuilder;
import com.azure.cosmos.models.CosmosContainerProperties;
import com.multiclouddb.api.MulticloudDbClientConfig;
import com.multiclouddb.api.ProviderId;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.net.URI;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutionException;

/** Emulator-only fixtures, using native SDKs rather than the portable runtime client. */
public final class ConformanceResources {
    private static final Set<ProviderId> PREPARED = new HashSet<>();

    private ConformanceResources() {}

    public static synchronized void prepare(ProviderId provider)
            throws ExecutionException, InterruptedException {
        if (PREPARED.contains(provider)) return;
        var config = ConformanceConfig.forProvider(provider);
        var address = ConformanceHarness.defaultAddress(provider);
        switch (provider.id()) {
            case "cosmos" -> {
                try (var nativeClient = new CosmosClientBuilder()
                        .endpoint(config.connection().get("endpoint"))
                        .key(config.connection().get("key"))
                        .gatewayMode()
                        .buildClient()) {
                    nativeClient.createDatabaseIfNotExists(address.database());
                    nativeClient.getDatabase(address.database()).createContainerIfNotExists(
                            new CosmosContainerProperties(address.collection(), "/partitionKey"));
                }
            }
            case "dynamo" -> prepareDynamo(config, address.database() + "__" + address.collection());
            case "spanner" -> SpannerTestSchema.ensureSchema(address.database(), address.collection());
            default -> throw new IllegalArgumentException("Unsupported fixture provider: " + provider.id());
        }
        PREPARED.add(provider);
    }

    private static void prepareDynamo(MulticloudDbClientConfig config, String table) {
        try (var nativeClient = DynamoDbClient.builder()
                .endpointOverride(URI.create(config.connection().get("endpoint")))
                .region(Region.of(config.connection().get("region")))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                        config.auth().get("accessKeyId"), config.auth().get("secretAccessKey"))))
                .build()) {
            try {
                nativeClient.createTable(CreateTableRequest.builder().tableName(table)
                        .keySchema(
                                KeySchemaElement.builder().attributeName("partitionKey").keyType(KeyType.HASH).build(),
                                KeySchemaElement.builder().attributeName("sortKey").keyType(KeyType.RANGE).build())
                        .attributeDefinitions(
                                AttributeDefinition.builder().attributeName("partitionKey")
                                        .attributeType(ScalarAttributeType.S).build(),
                                AttributeDefinition.builder().attributeName("sortKey")
                                        .attributeType(ScalarAttributeType.S).build())
                        .billingMode(BillingMode.PAY_PER_REQUEST).build());
            } catch (ResourceInUseException alreadyExists) {
                // Another fixture or a previous run already created the table.
            }
            try (var waiter = nativeClient.waiter()) {
                waiter.waitUntilTableExists(DescribeTableRequest.builder().tableName(table).build())
                        .matched().response().orElseThrow(() ->
                                new IllegalStateException("DynamoDB fixture table did not become ready: " + table));
            }
        }
    }
}
