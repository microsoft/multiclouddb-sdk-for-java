// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.cosmos;

import com.azure.core.credential.TokenCredential;
import com.azure.cosmos.*;
import com.azure.cosmos.models.*;
import com.azure.identity.DefaultAzureCredentialBuilder;
import com.multiclouddb.api.*;
import com.multiclouddb.api.OperationNames;
import com.multiclouddb.api.query.TranslatedQuery;
import com.multiclouddb.spi.MulticloudDbProviderClient;
import com.multiclouddb.spi.SdkUserAgent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Azure Cosmos DB provider client implementing CRUD + query with continuation
 * token paging.
 * <p>
 * Connection config keys:
 * <ul>
 * <li>{@code endpoint} — Cosmos account endpoint URL (required)</li>
 * <li>{@code key} — Cosmos account key (optional; omit to use
 *     {@link DefaultAzureCredentialBuilder})</li>
 * <li>{@code consistencyLevel} — read consistency override (optional; omit to
 *     inherit the Cosmos account's default consistency level). Accepted values
 *     (case-insensitive): {@code STRONG}, {@code BOUNDED_STALENESS},
 *     {@code SESSION}, {@code CONSISTENT_PREFIX}, {@code EVENTUAL}.
 *     The override must be equal to or weaker than the account's default.</li>
 * </ul>
 */
public class CosmosProviderClient implements MulticloudDbProviderClient {

    private static final Logger LOG = LoggerFactory.getLogger(CosmosProviderClient.class);

    private final CosmosClient cosmosClient;
    private final MulticloudDbClientConfig config;
    private final CosmosChangeFeedReader changeFeedReader;
    /**
     * Lifecycle flag flipped by {@link #close()}. Public CRUD/query/provisioning
     * entry points check this first via {@link #checkOpen(String)} and throw
     * {@link MulticloudDbErrorCategory#CLIENT_CLOSED} instead of leaking the
     * underlying {@code IllegalStateException} that the azure-cosmos SDK would
     * surface after its own close. Declared {@code volatile} so cross-thread
     * close → operation racing observes the flip without locking; double-close
     * is guarded by the {@code synchronized} {@link #close()} method.
     */
    private volatile boolean closed = false;


    /**
     * Constructs a Cosmos DB provider client from the supplied configuration.
     * <p>
     * Authentication is selected automatically:
     * <ul>
     *   <li>If {@code connection.key} is present, key-based authentication is used.</li>
     *   <li>Otherwise {@link DefaultAzureCredentialBuilder} is used, supporting
     *       Managed Identity, Azure CLI, environment variables, and the full
     *       DefaultAzureCredential chain.</li>
     * </ul>
     *
     * @param config client configuration carrying connection, auth, and options
     * @throws IllegalArgumentException if {@code connection.endpoint} is missing or blank,
     *                                  or if {@code connection.consistencyLevel} is present
     *                                  but not a valid consistency level value, or if a removed
     *                                  transport option is present
     * @throws MulticloudDbException with category {@code UNSUPPORTED_CAPABILITY}
     *         if extended Change Feed retention is requested while unsupported
     */
    public CosmosProviderClient(MulticloudDbClientConfig config) {
        if (config.changeFeed().hasExtendedRetention()
                && !CosmosCapabilities.CAPABILITIES.isSupported(Capability.EXTENDED_CHANGE_FEED_HISTORY)) {
            throw new MulticloudDbException(new MulticloudDbError(
                    MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY,
                    "Extended Change Feed retention is temporarily disabled",
                    ProviderId.COSMOS, "create", false,
                    Map.of("reason", "extended_retention_unavailable",
                            "capability", Capability.EXTENDED_CHANGE_FEED_HISTORY,
                            "requestedRetention", config.changeFeed().extendedRetention().orElseThrow().toString())));
        }
        this.config = config;
        String endpoint = config.connection().get(CosmosConstants.CONFIG_ENDPOINT);
        String key      = config.connection().get(CosmosConstants.CONFIG_KEY);

        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException(CosmosConstants.ERR_ENDPOINT_REQUIRED);
        }

        validateTransportConfig(config);
        String consistencyStr = config.connection().get(CosmosConstants.CONFIG_CONSISTENCY_LEVEL);
        ConsistencyLevel readConsistencyOverride = consistencyStr == null
                ? null
                : CosmosConstants.parseConsistencyLevel(consistencyStr);

        CosmosClientBuilder builder = new CosmosClientBuilder()
                .endpoint(endpoint)
                .contentResponseOnWriteEnabled(true);

        if (key != null && !key.isBlank()) {
            builder.key(key);
            LOG.info("Cosmos client using key-based authentication");
        } else {
            String tenantId = config.connection().get(CosmosConstants.CONFIG_TENANT_ID);
            DefaultAzureCredentialBuilder credentialBuilder = new DefaultAzureCredentialBuilder();
            if (tenantId != null && !tenantId.isBlank()) {
                credentialBuilder.tenantId(tenantId);
            }
            TokenCredential credential = credentialBuilder.build();
            builder.credential(credential);
            LOG.info("Cosmos client using DefaultAzureCredential (supports Managed Identity, Azure CLI, environment variables)");
        }

        GatewayConnectionConfig gatewayConfig = new GatewayConnectionConfig()
                .setHttp2ConnectionConfig(new Http2ConnectionConfig().setEnabled(true));
        builder.gatewayMode(gatewayConfig);

        if (readConsistencyOverride != null) {
            builder.consistencyLevel(readConsistencyOverride);
            LOG.warn("Cosmos read consistency override set to '{}'. " +
                    "This must be equal to or weaker than the account's default consistency level; " +
                    "a stronger override will cause a runtime error from the Cosmos DB service.",
                    readConsistencyOverride);
        }

        builder.userAgentSuffix(SdkUserAgent.userAgent(config));

        this.cosmosClient = builder.buildClient();
        logTransportConfiguration();
        // Stamp the configured extendedRetention onto every minted cursor so a
        // persisted token can outlive the 24h portable baseline up to the
        // server-side AVAD retention window. Defaults to the baseline when
        // the opt-in is not set, keeping the wire form unchanged for the
        // common case.
        long effectiveRetentionMillis = config.changeFeed().extendedRetention()
                .map(java.time.Duration::toMillis)
                .orElse(com.multiclouddb.api.changefeed.internal.CursorTokenCodec.MAX_TOKEN_AGE_MILLIS);
        this.changeFeedReader = CosmosCapabilities.CAPABILITIES.isSupported(Capability.CHANGE_FEED)
                ? new CosmosChangeFeedReader(ProviderId.COSMOS, effectiveRetentionMillis) : null;
        LOG.info("Cosmos client created for endpoint: {}", endpoint);
        LOG.info("Cosmos read consistency: {}", readConsistencyOverride != null ? readConsistencyOverride : "account default");
    }

    private static void validateTransportConfig(MulticloudDbClientConfig config) {
        if (config.connection().containsKey(CosmosConstants.REMOVED_CONNECTION_MODE_CONFIG)) {
            throw new IllegalArgumentException(
                    "Cosmos connection property '" + CosmosConstants.REMOVED_CONNECTION_MODE_CONFIG
                            + "' is no longer supported; "
                            + "Gateway mode is always used");
        }
        if (config.connection().containsKey(CosmosConstants.REMOVED_GATEWAY_HTTP2_CONFIG)) {
            throw new IllegalArgumentException(
                    "Cosmos connection property '" + CosmosConstants.REMOVED_GATEWAY_HTTP2_CONFIG
                            + "' is not supported; "
                            + "Gateway HTTP/2 is always enabled");
        }
        if (config.connection().containsKey(CosmosConstants.REMOVED_GATEWAY_V2_CONFIG)) {
            throw unsupportedGatewayVersionOption(CosmosConstants.REMOVED_GATEWAY_V2_CONFIG);
        }
        if (config.connection().containsKey(CosmosConstants.REMOVED_THIN_CLIENT_CONFIG)) {
            throw unsupportedGatewayVersionOption(CosmosConstants.REMOVED_THIN_CLIENT_CONFIG);
        }
    }

    private static IllegalArgumentException unsupportedGatewayVersionOption(String key) {
        return new IllegalArgumentException("Cosmos connection property '" + key
                + "' is not supported; Gateway V1/V2 routing is selected automatically "
                + "from account configuration by Azure Cosmos DB and its SDK");
    }

    private static void logTransportConfiguration() {
        LOG.info("Cosmos transport configured: Gateway mode, HTTP/2 enabled. "
                + "Gateway V1/V2 routing is selected automatically from account configuration "
                + "by Azure Cosmos DB and its SDK.");
    }

    /**
     * Inserts a new document into the specified container.
     * <p>
     * Before writing, two system fields are injected into the document:
     * <ul>
     *   <li>{@code id} — set to {@code key.sortKey()} if present, otherwise {@code key.partitionKey()}.
     *       This is the Cosmos DB item identifier required by the SDK.</li>
     *   <li>{@code partitionKey} — set to {@code key.partitionKey()}, matching the
     *       container's partition key path ({@code /partitionKey}).</li>
     * </ul>
     * Uses a {@code createItem} call with no pre-condition, so the operation fails with
     * {@link com.multiclouddb.api.MulticloudDbErrorCategory#CONFLICT} if an item with
     * the same {@code id} already exists in the partition.
     *
     * @param address the logical database + container to write to
     * @param key     the document key; {@code partitionKey} is required, {@code sortKey} is optional
     * @param document the document payload as a flat or nested map
     * @param options  operation options (currently unused by this provider; reserved for timeout support)
     * @throws com.multiclouddb.api.MulticloudDbException mapped from {@link CosmosException} —
     *         category {@code CONFLICT} (409) if the key already exists
     */
    @Override
    public OperationResponse<Void> create(ResourceAddress address, MulticloudDbKey key, Map<String, Object> document, OperationOptions options) {
        checkOpen(OperationNames.CREATE);
        try {
            CosmosContainer container = getContainer(address);
            Map<String, Object> doc = ItemMapper.write(document);
            doc.put(CosmosConstants.FIELD_ID, key.sortKey() != null ? key.sortKey() : key.partitionKey());
            doc.put(CosmosConstants.FIELD_PARTITION_KEY, key.partitionKey());
            if (options != null && options.ttlSeconds() != null) {
                doc.put(CosmosConstants.FIELD_TTL, options.ttlSeconds());
            }
            PartitionKey pk = resolvePartitionKey(key);
            CosmosItemResponse<Map<String, Object>> response = container.createItem(doc, pk, new CosmosItemRequestOptions());
            logItemDiagnostics(OperationNames.CREATE, address, response);
            return new OperationResponse<>(null, CosmosDiagnosticsMapper.from(response, OperationNames.CREATE));
        } catch (CosmosException e) {
            logExceptionDiagnostics(OperationNames.CREATE, address, e);
            throw CosmosErrorMapper.map(e, OperationNames.CREATE);
        }
    }

    /**
     * Reads a single document by its composite key.
     * <p>
     * Performs a direct point-read using the Cosmos DB {@code readItem} API, which is
     * the lowest-latency read path. The item is looked up by the Cosmos {@code id}
     * (derived from {@code key.sortKey()} or {@code key.partitionKey()}) within the
     * specified logical partition.
     *
     * @param address the logical database + container to read from
     * @param key     the document key; {@code partitionKey} is required, {@code sortKey} is optional
     * @param options operation options (currently unused by this provider)
     * @return a response with document result, or null result on HTTP 404
     * @throws com.multiclouddb.api.MulticloudDbException for any non-404 Cosmos error
     */
    @Override
    public OperationResponse<DocumentResult> read(ResourceAddress address, MulticloudDbKey key, OperationOptions options) {
        checkOpen(OperationNames.READ);
        try {
            CosmosContainer container = getContainer(address);
            PartitionKey pk = resolvePartitionKey(key);
            String cosmosId = key.sortKey() != null ? key.sortKey() : key.partitionKey();
            CosmosItemRequestOptions readOpts = new CosmosItemRequestOptions();
            var response = container.readItem(cosmosId, pk, readOpts, Map.class);
            logItemDiagnostics(OperationNames.READ, address, response);
            Map<?, ?> raw = response.getItem();
            if (raw == null) {
                return new OperationResponse<>(null, CosmosDiagnosticsMapper.from(response, OperationNames.READ));
            }

            DocumentMetadata metadata = null;
            if (options != null && options.includeMetadata()) {
                DocumentMetadata.Builder metaBuilder = DocumentMetadata.builder();
                if (response.getETag() != null) {
                    metaBuilder.version(response.getETag());
                }
                // _ts is a Unix epoch second — expose as lastModified
                Object timestamp = raw.get(CosmosConstants.SYS_TIMESTAMP);
                if (timestamp instanceof Number number) {
                    metaBuilder.lastModified(Instant.ofEpochSecond(number.longValue()));
                }
                metadata = metaBuilder.build();
            }
            return new OperationResponse<>(new DocumentResult(ItemMapper.document(raw), metadata),
                    CosmosDiagnosticsMapper.from(response, OperationNames.READ));
        } catch (CosmosException e) {
            if (e.getStatusCode() == 404) {
                return new OperationResponse<>(null, CosmosDiagnosticsMapper.from(e, OperationNames.READ));
            }
            logExceptionDiagnostics(OperationNames.READ, address, e);
            throw CosmosErrorMapper.map(e, OperationNames.READ);
        }
    }

    /**
     * Replaces an existing document in the specified container.
     * <p>
     * Uses the Cosmos DB {@code replaceItem} API, which requires the item to already
     * exist — the operation fails with {@link com.multiclouddb.api.MulticloudDbErrorCategory#NOT_FOUND}
     * if no matching item is found. The system fields {@code id} and {@code partitionKey}
     * are injected before the write, consistent with {@link #create}.
     *
     * @param address  the logical database + container
     * @param key      the document key identifying the item to replace
     * @param document the new document payload; replaces the entire stored document
     * @param options  operation options (currently unused by this provider)
     * @throws com.multiclouddb.api.MulticloudDbException category {@code NOT_FOUND} (404) if the item
     *         does not exist
     */
    @Override
    public OperationResponse<Void> update(ResourceAddress address, MulticloudDbKey key, Map<String, Object> document, OperationOptions options) {
        checkOpen(OperationNames.UPDATE);
        try {
            CosmosContainer container = getContainer(address);
            Map<String, Object> doc = ItemMapper.write(document);
            String cosmosId = key.sortKey() != null ? key.sortKey() : key.partitionKey();
            doc.put(CosmosConstants.FIELD_ID, cosmosId);
            doc.put(CosmosConstants.FIELD_PARTITION_KEY, key.partitionKey());
            if (options != null && options.ttlSeconds() != null) {
                doc.put(CosmosConstants.FIELD_TTL, options.ttlSeconds());
            }
            PartitionKey pk = resolvePartitionKey(key);
            CosmosItemResponse<Map<String, Object>> response = container.replaceItem(doc, cosmosId, pk, new CosmosItemRequestOptions());
            logItemDiagnostics(OperationNames.UPDATE, address, response);
            return new OperationResponse<>(null, CosmosDiagnosticsMapper.from(response, OperationNames.UPDATE));
        } catch (CosmosException e) {
            logExceptionDiagnostics(OperationNames.UPDATE, address, e);
            throw CosmosErrorMapper.map(e, OperationNames.UPDATE);
        }
    }

    /**
     * Creates or replaces a document (upsert semantics).
     * <p>
     * Uses the Cosmos DB {@code upsertItem} API, which inserts the item if it does not
     * exist, or replaces it completely if it does. The system fields {@code id} and
     * {@code partitionKey} are injected before the write.
     *
     * @param address  the logical database + container
     * @param key      the document key
     * @param document the document payload
     * @param options  operation options (currently unused by this provider)
     * @throws com.multiclouddb.api.MulticloudDbException on any Cosmos error
     */
    @Override
    public OperationResponse<Void> upsert(ResourceAddress address, MulticloudDbKey key, Map<String, Object> document, OperationOptions options) {
        checkOpen(OperationNames.UPSERT);
        try {
            CosmosContainer container = getContainer(address);
            Map<String, Object> doc = ItemMapper.write(document);
            doc.put(CosmosConstants.FIELD_ID, key.sortKey() != null ? key.sortKey() : key.partitionKey());
            doc.put(CosmosConstants.FIELD_PARTITION_KEY, key.partitionKey());
            if (options != null && options.ttlSeconds() != null) {
                doc.put(CosmosConstants.FIELD_TTL, options.ttlSeconds());
            }
            PartitionKey pk = resolvePartitionKey(key);
            CosmosItemResponse<Map<String, Object>> response = container.upsertItem(doc, pk, new CosmosItemRequestOptions());
            logItemDiagnostics(OperationNames.UPSERT, address, response);
            return new OperationResponse<>(null, CosmosDiagnosticsMapper.from(response, OperationNames.UPSERT));
        } catch (CosmosException e) {
            logExceptionDiagnostics(OperationNames.UPSERT, address, e);
            throw CosmosErrorMapper.map(e, OperationNames.UPSERT);
        }
    }

    /**
     * Deletes a document by its composite key.
     * <p>
     * Idempotent: a 404 (item not found) response is treated as success and the
     * call returns silently. This matches the natural behaviour of DynamoDB
     * {@code DeleteItem} and Spanner {@code Mutation.delete}, giving the SDK a
     * portable LCD contract: deleting a missing key is a no-op on every backend.
     * All other Cosmos errors are mapped via {@link CosmosErrorMapper}.
     *
     * @param address the logical database + container
     * @param key     the document key identifying the item to delete
     * @param options operation options (currently unused by this provider)
     * @throws com.multiclouddb.api.MulticloudDbException on any non-404 Cosmos error
     */
    @Override
    public OperationResponse<Void> delete(ResourceAddress address, MulticloudDbKey key, OperationOptions options) {
        checkOpen(OperationNames.DELETE);
        try {
            CosmosContainer container = getContainer(address);
            PartitionKey pk = resolvePartitionKey(key);
            String cosmosId = key.sortKey() != null ? key.sortKey() : key.partitionKey();
            CosmosItemResponse<Object> response = container.deleteItem(cosmosId, pk, new CosmosItemRequestOptions());
            logItemDiagnostics(OperationNames.DELETE, address, response);
            return new OperationResponse<>(null, CosmosDiagnosticsMapper.from(response, OperationNames.DELETE));
        } catch (CosmosException e) {
            if (e.getStatusCode() == 404) {
                return new OperationResponse<>(null, CosmosDiagnosticsMapper.from(e, OperationNames.DELETE));
            }
            logExceptionDiagnostics(OperationNames.DELETE, address, e);
            throw CosmosErrorMapper.map(e, OperationNames.DELETE);
        }
    }

    /**
     * Executes a query and returns a single page of results.
     * <p>
     * Query routing logic (evaluated in order):
     * <ol>
     *   <li>If {@link QueryRequest#nativeExpression()} is set, it is used as-is as the
     *       Cosmos SQL string (native passthrough).</li>
     *   <li>If {@link QueryRequest#expression()} is set, it is used as the Cosmos SQL
     *       WHERE expression.</li>
     *   <li>If neither is set, {@code SELECT * FROM c} is used (full container scan).</li>
     * </ol>
     * Named parameters ({@code @name} syntax) from {@link QueryRequest#parameters()} are
     * bound as {@link SqlParameter} values. Parameter names that do not already start with
     * {@code @} are prefixed automatically.
     * <p>
     * If {@link QueryRequest#partitionKey()} is set, the query is scoped to a single
     * logical partition via {@link CosmosQueryRequestOptions#setPartitionKey}, avoiding
     * a cross-partition fan-out.
     * <p>
     * Only the first page of results is returned; pass the returned
     * {@link QueryPage#continuationToken()} in the next request to page forward.
     *
     * @param address the logical database + container to query
     * @param query   query request containing expression, parameters, page size, and
     *                optional continuation token
     * @param options operation options (currently unused by this provider)
     * @return a page of results; {@link QueryPage#continuationToken()} is non-null when
     *         more pages are available
     * @throws com.multiclouddb.api.MulticloudDbException on any Cosmos query error
     */
    @Override
    public QueryPage query(ResourceAddress address, QueryRequest query, OperationOptions options) {
        checkOpen(OperationNames.QUERY);
        try {
            CosmosContainer container = getContainer(address);
            CosmosQueryRequestOptions queryOptions = new CosmosQueryRequestOptions();
            if (query.partitionKey() != null) {
                queryOptions.setPartitionKey(new PartitionKey(query.partitionKey()));
            }
            if (query.maxPageSize() != null) {
                queryOptions.setMaxBufferedItemCount(query.maxPageSize());
            }

            String expression = query.nativeExpression() != null ? query.nativeExpression() : query.expression();
            if (expression == null || expression.isBlank()) {
                expression = CosmosConstants.QUERY_SELECT_ALL;
            }

            // Apply TOP N and ORDER BY for non-native expressions
            if (query.nativeExpression() == null) {
                expression = applyResultSetControl(expression, query);
            }

            List<SqlParameter> sqlParams = new ArrayList<>();
            if (query.parameters() != null) {
                for (Map.Entry<String, Object> entry : query.parameters().entrySet()) {
                    String paramName = entry.getKey().startsWith(CosmosConstants.QUERY_PARAM_PREFIX)
                            ? entry.getKey()
                            : CosmosConstants.QUERY_PARAM_PREFIX + entry.getKey();
                    sqlParams.add(new SqlParameter(paramName, entry.getValue()));
                }
            }

            SqlQuerySpec sqlQuery = new SqlQuerySpec(expression, sqlParams);
            int pageSize = query.maxPageSize() != null ? query.maxPageSize() : CosmosConstants.PAGE_SIZE_DEFAULT;
            List<Map<String, Object>> items = new ArrayList<>();
            String continuationToken = null;
            java.time.Instant queryStart = java.time.Instant.now();

            Iterable<FeedResponse<Object>> pages;
            if (query.continuationToken() != null) {
                pages = container.queryItems(sqlQuery, queryOptions, Object.class)
                        .iterableByPage(query.continuationToken(), pageSize);
            } else {
                pages = container.queryItems(sqlQuery, queryOptions, Object.class)
                        .iterableByPage(pageSize);
            }

            for (FeedResponse<Object> page : pages) {
                for (Object item : page.getResults()) {
                    items.add(toMap(item));
                }
                continuationToken = page.getContinuationToken();
                OperationDiagnostics diag = buildFeedDiagnostics(OperationNames.QUERY, address, page,
                        items.size(), java.time.Duration.between(queryStart, java.time.Instant.now()));
                return new QueryPage(items, continuationToken, diag);
            }

            OperationDiagnostics emptyDiag = OperationDiagnostics
                    .builder(ProviderId.COSMOS, OperationNames.QUERY,
                            java.time.Duration.between(queryStart, java.time.Instant.now()))
                    .itemCount(0).build();
            return new QueryPage(items, continuationToken, emptyDiag);
        } catch (CosmosException e) {
            logExceptionDiagnostics(OperationNames.QUERY, address, e);
            throw CosmosErrorMapper.map(e, OperationNames.QUERY);
        }
    }

    /**
     * Executes a pre-translated portable query and returns a single page of results.
     * <p>
     * Called by the internal {@code DefaultMulticloudDbClient} after
     * the portable expression has been parsed, validated, and translated into Cosmos SQL
     * by {@link CosmosExpressionTranslator}. Named parameters from
     * {@link TranslatedQuery#namedParameters()} are bound directly as
     * {@link SqlParameter} values.
     * <p>
     * If {@link QueryRequest#partitionKey()} is set the query is scoped to a single
     * partition, consistent with {@link #query}.
     *
     * @param address    the logical database + container to query
     * @param translated the Cosmos SQL string and bound named parameters produced by the
     *                   expression translator
     * @param query      the original query request (used for page size, continuation
     *                   token, and partition key)
     * @param options    operation options (currently unused by this provider)
     * @return a page of results with an optional continuation token
     * @throws com.multiclouddb.api.MulticloudDbException on any Cosmos query error
     */
    @Override
    public QueryPage queryWithTranslation(ResourceAddress address, TranslatedQuery translated,
            QueryRequest query, OperationOptions options) {
        checkOpen(OperationNames.QUERY_WITH_TRANSLATION);
        try {
            CosmosContainer container = getContainer(address);
            CosmosQueryRequestOptions queryOptions = new CosmosQueryRequestOptions();
            if (query.partitionKey() != null) {
                queryOptions.setPartitionKey(new PartitionKey(query.partitionKey()));
            }
            if (query.maxPageSize() != null) {
                queryOptions.setMaxBufferedItemCount(query.maxPageSize());
            }

            List<SqlParameter> sqlParams = new ArrayList<>();
            for (Map.Entry<String, Object> entry : translated.namedParameters().entrySet()) {
                sqlParams.add(new SqlParameter(entry.getKey(), entry.getValue()));
            }

            String sql = applyResultSetControl(translated.queryString(), query);
            SqlQuerySpec sqlQuery = new SqlQuerySpec(sql, sqlParams);
            int pageSize = query.maxPageSize() != null ? query.maxPageSize() : CosmosConstants.PAGE_SIZE_DEFAULT;
            List<Map<String, Object>> items = new ArrayList<>();
            String continuationToken = null;
            java.time.Instant queryStart = java.time.Instant.now();

            Iterable<FeedResponse<Object>> pages;
            if (query.continuationToken() != null) {
                pages = container.queryItems(sqlQuery, queryOptions, Object.class)
                        .iterableByPage(query.continuationToken(), pageSize);
            } else {
                pages = container.queryItems(sqlQuery, queryOptions, Object.class)
                        .iterableByPage(pageSize);
            }

            for (FeedResponse<Object> page : pages) {
                for (Object item : page.getResults()) {
                    items.add(toMap(item));
                }
                continuationToken = page.getContinuationToken();
                OperationDiagnostics diag = buildFeedDiagnostics(OperationNames.QUERY_WITH_TRANSLATION, address,
                        page, items.size(), java.time.Duration.between(queryStart, java.time.Instant.now()));
                return new QueryPage(items, continuationToken, diag);
            }

            OperationDiagnostics emptyDiag = OperationDiagnostics
                    .builder(ProviderId.COSMOS, OperationNames.QUERY,
                            java.time.Duration.between(queryStart, java.time.Instant.now()))
                    .itemCount(0).build();
            return new QueryPage(items, continuationToken, emptyDiag);
        } catch (CosmosException e) {
            logExceptionDiagnostics(OperationNames.QUERY_WITH_TRANSLATION, address, e);
            throw CosmosErrorMapper.map(e, OperationNames.QUERY);
        }
    }

    @Override
    public CapabilitySet capabilities() {
        return CosmosCapabilities.CAPABILITIES;
    }

    @Override
    public ProviderId providerId() {
        return ProviderId.COSMOS;
    }

    @Override
    public void close() {
        if (closed) return;
        synchronized (this) {
            if (closed) return;
            closed = true;
            cosmosClient.close();
        }
    }

    /**
     * Guards public entry points against use after {@link #close()}.
     * <p>
     * Provider-level mirror of the facade guard in
     * {@code DefaultMulticloudDbClient.checkOpen(String)}: callers that talk
     * directly to the SPI (e.g., conformance harnesses, test fixtures) still
     * see a typed {@link MulticloudDbErrorCategory#CLIENT_CLOSED} envelope
     * rather than a raw {@code IllegalStateException} from azure-cosmos.
     *
     * @param operation the caller's operation name from {@link OperationNames}
     */
    private void checkOpen(String operation) {
        if (closed) {
            throw new MulticloudDbException(new MulticloudDbError(
                    MulticloudDbErrorCategory.CLIENT_CLOSED,
                    "CosmosProviderClient has been closed",
                    ProviderId.COSMOS, operation, false, Map.of()));
        }
    }

    // ── Change Feed ──────────────────────────────────────────────────────────

    @Override
    public java.util.List<com.multiclouddb.api.changefeed.ChangeFeedCursor> listCursors(
            ResourceAddress address) {
        checkOpen(OperationNames.LIST_CURSORS);
        if (!capabilities().isSupported(Capability.CHANGE_FEED)) {
            return MulticloudDbProviderClient.super.listCursors(address);
        }
        CosmosContainer container = getContainer(address);
        return changeFeedReader.listCursors(container, address);
    }

    @Override
    public com.multiclouddb.api.changefeed.ChangeFeedPage readChanges(
            ResourceAddress address,
            com.multiclouddb.api.changefeed.ChangeFeedCursor cursor,
            OperationOptions options) {
        checkOpen(OperationNames.READ_CHANGES);
        if (!capabilities().isSupported(Capability.CHANGE_FEED)) {
            return MulticloudDbProviderClient.super.readChanges(address, cursor, options);
        }
        CosmosContainer container = getContainer(address);
        return changeFeedReader.readChanges(container, address, cursor, options);
    }

    // ── Provisioning ─────────────────────────────────────────────────────────

    /**
     * Creates the Cosmos DB database if it does not already exist (idempotent).
     * <p>
     * Uses the data-plane {@code createDatabaseIfNotExists} call. No management
     * or ARM SDK dependency is required.
     * <p>
     * <b>Permission requirement:</b> The caller must hold a role that permits
     * control-plane database creation (e.g., <em>Cosmos DB Operator</em> or
     * key-based authentication). When operating under a data-plane-only RBAC role
     * (e.g., <em>Cosmos DB Built-in Data Contributor</em>), this call will fail
     * with a {@code PERMISSION_DENIED} error. In that case provision the database
     * out-of-band (Azure Portal, CLI, or Bicep/Terraform) and do not call this
     * method.
     *
     * @param database the logical database name to create if absent
     * @throws MulticloudDbException with category {@code PERMISSION_DENIED} when the
     *                               caller lacks control-plane permissions, or
     *                               category {@code INTERNAL_ERROR} for other failures
     */
    @Override
    public void ensureDatabase(String database) {
        checkOpen(OperationNames.ENSURE_DATABASE);
        try {
            cosmosClient.createDatabaseIfNotExists(database);
            LOG.info("ensureDatabase: created or verified Cosmos database '{}'", database);
        } catch (CosmosException e) {
            throw CosmosErrorMapper.map(e, OperationNames.ENSURE_DATABASE);
        }
    }

    /**
     * Creates the Cosmos DB container if it does not already exist (idempotent).
     * <p>
     * The container is always created with partition key path
     * {@code /partitionKey}, matching the system field injected by the CRUD
     * methods.
     *
     * @param address the logical database + container address
     * @throws MulticloudDbException if creation fails
     */
    @Override
    public void ensureContainer(ResourceAddress address) {
        checkOpen(OperationNames.ENSURE_CONTAINER);
        try {
            CosmosDatabase db = cosmosClient.getDatabase(address.database());
            CosmosContainerProperties props = new CosmosContainerProperties(
                    address.collection(), CosmosConstants.PARTITION_KEY_PATH);
            // If the user opted in to extended change-feed retention via
            // MulticloudDbClientConfig.builder().changeFeed(ChangeFeedConfig
            // .builder().extendedRetention(...).build()), provision the
            // container with an AVAD ChangeFeedPolicy carrying that retention.
            // The build-time capability gate in MulticloudDbClientFactory
            // guarantees we only get here if the provider declared
            // EXTENDED_CHANGE_FEED_HISTORY_CAP, so the policy is always safe
            // to set when hasExtendedRetention() is true.
            boolean optIn = config.changeFeed().hasExtendedRetention();
            Duration requestedRetention = optIn
                    ? config.changeFeed().extendedRetention().orElseThrow()
                    : null;
            if (optIn) {
                props.setChangeFeedPolicy(
                        ChangeFeedPolicy.createAllVersionsAndDeletesPolicy(requestedRetention));
                LOG.info("ensureContainer: provisioning Cosmos container '{}/{}' with "
                                + "AVAD ChangeFeedPolicy retention={}",
                        address.database(), address.collection(), requestedRetention);
            }
            db.createContainerIfNotExists(props);
            LOG.info("ensureContainer: created or verified Cosmos container '{}/{}'",
                    address.database(), address.collection());

            // Cosmos's createContainerIfNotExists is a no-op when the container
            // already exists — props (including the new ChangeFeedPolicy) is
            // silently discarded. Under the opt-in path we must read back the
            // container's active policy and refuse silently honouring an
            // already-existing non-AVAD or weaker-retention container. Cosmos
            // has no public SDK API to update an existing container's
            // ChangeFeedPolicy in place, so the correct behaviour is to throw
            // UNSUPPORTED_CAPABILITY(reason=extended_retention_not_enacted)
            // with both requested and active retention values so the operator
            // can drop-and-recreate or roll back the opt-in.
            if (optIn) {
                CosmosContainer existing = db.getContainer(address.collection());
                CosmosContainerProperties active = existing.read().getProperties();
                ChangeFeedPolicy activePolicy = active.getChangeFeedPolicy();
                // Coalesce BOTH null axes:
                //   (a) activePolicy == null  →  no ChangeFeedPolicy at all
                //   (b) activePolicy != null  →  AVAD-retention getter returns
                //       null when the policy is LATEST_VERSION (the Cosmos
                //       Java SDK's convention for "this getter is not
                //       applicable to this policy mode")
                // Without (b), a container created with the historical pre-
                // AVAD default policy throws NullPointerException on
                // activeAvadRetention.toString() / Map.of(...) below, leaking
                // a provider-specific exception type through the portable
                // surface instead of the documented UNSUPPORTED_CAPABILITY
                // envelope.
                Duration activeAvadRetention = activePolicy == null
                        ? null
                        : activePolicy.getRetentionDurationForAllVersionsAndDeletesPolicy();
                if (!requestedRetention.equals(activeAvadRetention)) {
                    String activeDescription;
                    if (activePolicy == null) {
                        activeDescription = "no ChangeFeedPolicy at all";
                    } else if (activeAvadRetention == null) {
                        activeDescription = "a non-AVAD ChangeFeedPolicy "
                                + "(LATEST_VERSION — the historical default)";
                    } else {
                        activeDescription = "an AVAD ChangeFeedPolicy with retention="
                                + activeAvadRetention;
                    }
                    throw new MulticloudDbException(new MulticloudDbError(
                            MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY,
                            "Cosmos container '" + address.database() + "/" + address.collection()
                                    + "' already exists with " + activeDescription + ". "
                                    + "Cosmos cannot update an existing container's ChangeFeedPolicy "
                                    + "in place — ensureContainer cannot enact the requested "
                                    + "extendedRetention(" + requestedRetention + ") without "
                                    + "dropping and recreating the container. Drop the container "
                                    + "(losing data!) and re-run ensureContainer, or revert to "
                                    + (activeAvadRetention != null
                                            ? "ChangeFeedConfig.extendedRetention(" + activeAvadRetention + ")."
                                            : "the default ChangeFeedConfig (no extended retention)."),
                            ProviderId.COSMOS, OperationNames.ENSURE_CONTAINER, false,
                            // String.valueOf is null-safe so Map.of never sees null.
                            // "capability" mirrors the factory and Dynamo gates so
                            // observability consumers grouping by providerDetails.capability
                            // never see null on this failure path.
                            Map.of("reason", "extended_retention_not_enacted",
                                    "capability", Capability.EXTENDED_CHANGE_FEED_HISTORY,
                                    "requestedRetention", requestedRetention.toString(),
                                    "activeRetention", String.valueOf(activeAvadRetention))));
                }
            }
        } catch (CosmosException e) {
            // Only consult the continuous-backup fingerprint when the caller
            // actually opted in to extended retention. Without this gate, v1
            // callers can see UNSUPPORTED_CAPABILITY where they used to see
            // INVALID_REQUEST for unrelated 400s that mention PITR / continuous
            // backup — breaking the "bit-for-bit identical to v1" guarantee
            // documented for callers that never touch ChangeFeedConfig.
            if (config.changeFeed().hasExtendedRetention()) {
                MulticloudDbException normalized =
                        maybeContinuousBackupRequired(e, OperationNames.ENSURE_CONTAINER);
                if (normalized != null) throw normalized;
            }
            throw CosmosErrorMapper.map(e, OperationNames.ENSURE_CONTAINER);
        }
    }

    /**
     * Re-maps a Cosmos 400 BadRequest whose message fingerprint indicates the
     * account does not have Continuous Backup enabled (a prerequisite for AVAD
     * change-feed policies with >7d retention) into a portable
     * {@link MulticloudDbErrorCategory#UNSUPPORTED_CAPABILITY UNSUPPORTED_CAPABILITY}
     * envelope tagged {@code reason=continuous_backup_required}.
     * <p>
     * Without this re-mapping a callers would see a generic INVALID_REQUEST
     * and have to substring-match the message to disambiguate provisioning
     * failures from genuine input validation. Returns {@code null} if the
     * exception does not match the fingerprint, so the caller falls through
     * to the generic mapper.
     */
    private MulticloudDbException maybeContinuousBackupRequired(CosmosException e, String operation) {
        if (e.getStatusCode() != 400) return null;
        String msg = e.getMessage();
        if (msg == null) return null;
        String lower = msg.toLowerCase(Locale.ROOT);
        boolean fingerprint = false;
        for (String needle : CosmosConstants.CONTINUOUS_BACKUP_FINGERPRINTS) {
            if (lower.contains(needle)) { fingerprint = true; break; }
        }
        if (!fingerprint) return null;
        return new MulticloudDbException(new MulticloudDbError(
                MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY,
                "Cosmos account does not have Continuous Backup enabled, which is required "
                        + "for AVAD ChangeFeedPolicy (the basis for portable change-feed history "
                        + "beyond the 24h baseline). Enable Continuous Backup (7d or 30d tier) on "
                        + "the account; the tier ceiling caps the maximum value you can pass to "
                        + "ChangeFeedConfig.extendedRetention(...). Underlying message: " + msg,
                ProviderId.COSMOS, operation, false,
                Map.of("reason", "continuous_backup_required",
                        "statusCode", String.valueOf(e.getStatusCode()))), e)
                .withDiagnostics(CosmosDiagnosticsMapper.from(e, operation));
    }

    /**
     * Returns the {@link CosmosContainer} handle for the given resource address.
     * Does not make a network call — the Cosmos SDK resolves the container lazily.
     *
     * @param address the logical database + container
     * @return a live {@link CosmosContainer} reference
     */
    private CosmosContainer getContainer(ResourceAddress address) {
        CosmosDatabase database = cosmosClient.getDatabase(address.database());
        return database.getContainer(address.collection());
    }

    /**
     * Resolves the Cosmos DB {@link PartitionKey} from the portable {@link MulticloudDbKey}.
     * The partition key value is always {@code key.partitionKey()}.
     *
     * @param key the portable document key
     * @return the Cosmos SDK partition key object
     */
    private PartitionKey resolvePartitionKey(MulticloudDbKey key) {
        return new PartitionKey(key.partitionKey());
    }

    /**
     * Returns {@code true} if the SQL string already contains a syntactic
     * {@code ORDER BY} clause.
     * <p>
     * Uses a word-boundary regex rather than a plain {@code contains()} call so that
     * string literals in the query (e.g. {@code WHERE c.note = 'place order by friday'})
     * do not produce false positives. String literals are stripped before the check via
     * {@link #stripStringLiterals(String)}, which correctly handles SQL-escaped quotes
     * (doubled single quotes: {@code ''}).
     */
    private static final Pattern ORDER_BY_PATTERN =
            Pattern.compile("(?i)\\bORDER\\s+BY\\b");

    /**
     * Matches aggregate functions that Cosmos DB forbids combining with ORDER BY.
     * Covers: COUNT, SUM, MIN, MAX, AVG — both plain and SELECT VALUE variants.
     */
    private static final Pattern AGGREGATE_PATTERN =
            Pattern.compile("(?i)\\b(COUNT|SUM|MIN|MAX|AVG)\\s*\\(|\\bGROUP\\s+BY\\b");

    private static boolean containsOrderBy(String sql) {
        return ORDER_BY_PATTERN.matcher(stripStringLiterals(sql)).find();
    }

    private static boolean containsAggregate(String sql) {
        return AGGREGATE_PATTERN.matcher(stripStringLiterals(sql)).find();
    }

    /**
     * Matches SQL single-quoted string literals, including those that contain
     * SQL-escaped single quotes (doubled: {@code ''}).
     * <p>
     * Pattern: {@code '(?:[^']|'')*'} — matches the opening quote, then zero or
     * more of either a non-quote character or a doubled-quote escape, then the
     * closing quote. This correctly handles {@code 'it''s order by'} as a single
     * token, preventing {@code s order by'} from leaking into keyword detection.
     * <p>
     * Pre-compiled as a {@code static final} field to avoid per-call regex
     * compilation overhead.
     */
    private static final Pattern STRING_LITERAL_PATTERN =
            Pattern.compile("'(?:[^']|'')*'");

    /**
     * Replaces all single-quoted string literals in a SQL fragment with empty
     * placeholders so that keyword detection is not confused by literal content.
     * Uses the pre-compiled {@link #STRING_LITERAL_PATTERN}.
     */
    private static String stripStringLiterals(String sql) {
        return STRING_LITERAL_PATTERN.matcher(sql).replaceAll("''");
    }

    /**
     * Applies TOP N (limit) and ORDER BY from the query request to a Cosmos SQL string.
     * <p>
     * For TOP N: rewrites {@code SELECT} to {@code SELECT TOP N} when limit is set.
     * <p>
     * For ORDER BY: appends {@code ORDER BY c.field ASC/DESC} when an explicit
     * {@code orderBy} is set, or appends {@code ORDER BY c.id ASC} as a default for
     * all queries without an explicit order (to match DynamoDB's implicit sort behavior).
     * <p>
     * The default {@code ORDER BY} is <b>skipped</b> when:
     * <ul>
     *   <li>The SQL already contains an {@code ORDER BY} clause (idempotency guard —
     *       uses a word-boundary regex so string literals containing "order by" are
     *       not mistakenly detected).</li>
     *   <li>The SQL contains an aggregate function ({@code COUNT}, {@code SUM},
     *       {@code MIN}, {@code MAX}, {@code AVG}) or a {@code GROUP BY} clause —
     *       Cosmos DB rejects {@code ORDER BY} on aggregate queries.</li>
     * </ul>
     * <p>
     * Package-private and static for unit testing.
     */
    static String applyResultSetControl(String sql, QueryRequest query) {
        String result = sql;

        // Apply TOP N — rewrite SELECT to SELECT TOP N using a boolean flag to
        // track success, avoiding false positives from field names that contain
        // the substring "TOP" (e.g. "topic", "topology", "stopper").
        if (query.limit() != null) {
            boolean topApplied = false;

            // Pattern 1: "SELECT VALUE c ..." — Cosmos scalar projection
            String r1 = result.replaceFirst("(?i)^SELECT\\s+VALUE\\s+c\\b",
                    "SELECT TOP " + query.limit() + " VALUE c");
            if (!r1.equals(result)) {
                result = r1;
                topApplied = true;
            }

            // Pattern 2: "SELECT * ..." — full document projection
            if (!topApplied) {
                String r2 = result.replaceFirst("(?i)^SELECT\\s+\\*",
                        "SELECT TOP " + query.limit() + " *");
                if (!r2.equals(result)) {
                    result = r2;
                    topApplied = true;
                }
            }

            // Pattern 3: any other SELECT (custom projections, aliases, etc.)
            if (!topApplied) {
                result = result.replaceFirst("(?i)^SELECT\\b",
                        "SELECT TOP " + query.limit());
            }
        }

        // Apply ORDER BY
        if (query.orderBy() != null && !query.orderBy().isEmpty()) {
            StringBuilder orderClause = new StringBuilder(" ORDER BY ");
            for (int i = 0; i < query.orderBy().size(); i++) {
                SortOrder so = query.orderBy().get(i);
                if (i > 0) orderClause.append(", ");
                orderClause.append("c.").append(so.field()).append(" ").append(so.direction().name());
            }
            result = result + orderClause;
        } else if (!containsOrderBy(result) && !containsAggregate(result)) {
            // DynamoDB Query implicitly sorts by range key within a partition; DynamoDB
            // Scan sorts per-page in memory. Cosmos has no implicit ordering, so always
            // append ORDER BY c.id ASC to ensure sorted results on every query.
            // For single-page results both providers return identically sorted output.
            // For multi-page cross-partition queries Cosmos is globally sorted server-side,
            // which is strictly better than DynamoDB's per-page sort — this is a documented
            // capability difference, not a bug.
            // Guards:
            //  1. Skip if SQL already has ORDER BY (prevents double-ORDER BY on native exprs).
            //     Uses word-boundary regex — plain contains() would falsely match string
            //     literals like WHERE c.note = 'place order by friday'.
            //  2. Skip if SQL is an aggregate query (COUNT/SUM/MIN/MAX/AVG, GROUP BY) —
            //     Cosmos DB rejects ORDER BY on aggregate expressions at runtime.
            result = result + " ORDER BY c.id ASC";
        }

        return result;
    }

    /**
     * Logs per-operation diagnostics from a {@link CosmosItemResponse} at DEBUG
     * level: activity ID (request correlation), request charge (RU cost), and
     * HTTP status code.
     */
    private void logItemDiagnostics(String operation, ResourceAddress address,
            CosmosItemResponse<?> response) {
        CosmosDiagnosticsLogger.logItem(operation, address, response, config.nativeDiagnosticsEnabled());
    }

    private void logFeedDiagnostics(String operation, ResourceAddress address,
            FeedResponse<?> page, int itemCount) {
        CosmosDiagnosticsLogger.logFeed(operation, address, page, itemCount);
    }

    private void logExceptionDiagnostics(String operation, ResourceAddress address,
            CosmosException e) {
        CosmosDiagnosticsLogger.logException(operation, address, e);
    }

    /**
     * Builds {@link OperationDiagnostics} from a {@link FeedResponse}, logs them
     * at DEBUG level, and logs full native diagnostics when opted-in via config.
     */
    private OperationDiagnostics buildFeedDiagnostics(String operation, ResourceAddress address,
            FeedResponse<?> page, int itemCount, java.time.Duration duration) {
        OperationDiagnostics diag = CosmosDiagnosticsMapper.from(page, operation).toBuilder()
                .duration(duration)
                .itemCount(itemCount)
                .build();

        LOG.debug("cosmos.diagnostics op={} db={} col={} requestCharge={} itemCount={} hasMore={}",
                operation, address.database(), address.collection(),
                diag.requestCharge(), itemCount, page.getContinuationToken() != null);

        if (config.nativeDiagnosticsEnabled()) {
            CosmosDiagnostics native_ = page.getCosmosDiagnostics();
            if (native_ != null) {
                LOG.info("cosmos.native-diagnostics op={} db={} col={} details={}",
                        operation, address.database(), address.collection(), native_);
            }
        }
        return diag;
    }

    /**
     * Converts a Cosmos SDK response item into a plain
     * {@code Map<String, Object>} for return on the public API surface.
     *
     * @param item the native query result item returned by the Cosmos SDK; may be {@code null}
     * @return a map representation, or {@code null} if {@code item} is {@code null}
     */
    private Map<String, Object> toMap(Object item) {
        return ItemMapper.queryRow(item);
    }
}
