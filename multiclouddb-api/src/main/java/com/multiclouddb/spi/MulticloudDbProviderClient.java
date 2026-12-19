// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.spi;

import com.multiclouddb.api.Capability;
import com.multiclouddb.api.CapabilitySet;
import com.multiclouddb.api.DocumentResult;
import com.multiclouddb.api.MulticloudDbClientConfig;
import com.multiclouddb.api.MulticloudDbError;
import com.multiclouddb.api.MulticloudDbErrorCategory;
import com.multiclouddb.api.MulticloudDbException;
import com.multiclouddb.api.MulticloudDbKey;
import com.multiclouddb.api.OperationNames;
import com.multiclouddb.api.OperationOptions;
import com.multiclouddb.api.OperationResponse;
import com.multiclouddb.api.ProviderId;
import com.multiclouddb.api.QueryPage;
import com.multiclouddb.api.QueryRequest;
import com.multiclouddb.api.ResourceAddress;
import com.multiclouddb.api.changefeed.ChangeFeedCursor;
import com.multiclouddb.api.changefeed.ChangeFeedPage;
import com.multiclouddb.api.query.TranslatedQuery;

import java.time.Duration;
import java.util.Map;

/**
 * SPI contract for a provider client that implements CRUD + query operations.
 * Provider adapters create instances of this interface.
 * Write inputs follow {@link com.multiclouddb.api.MulticloudDbClient}'s neutral
 * value contract. Implementations must not mutate or retain caller input after
 * return, and must detach returned data from retained native response state.
 * Point and query methods must return a non-null {@link OperationResponse} with non-null
 * diagnostics, including on an ordinary read miss or idempotent delete.
 * Native metadata may be unavailable; the public wrapper finalizes timing and outcome.
 * Resources and their schemas must be provisioned outside the SDK before use.
 */
public interface MulticloudDbProviderClient extends AutoCloseable {

    /**
     * Timeout to forward to the native SDK, or null to use its native defaults.
     * The portable client supplies the effective timeout. The fallback also
     * supports direct SPI calls with unresolved or absent options.
     */
    static Duration requestTimeout(MulticloudDbClientConfig config, OperationOptions options) {
        Duration timeout = options == null ? null : options.timeout();
        return timeout != null ? timeout : config.defaultOptions().timeout();
    }

    /**
     * Insert a new document. Fails if a document with the same key already exists.
     *
     * @return non-null response with null result and available provider metadata
     * @throws MulticloudDbException with category CONFLICT if the key already exists
     */
    OperationResponse<Void> create(ResourceAddress address, MulticloudDbKey key, Map<String, Object> document, OperationOptions options);

    /**
     * Read a document by key.
     *
     * @return a non-null response with null result on a read miss; the public wrapper finalizes timing
     */
    OperationResponse<DocumentResult> read(ResourceAddress address, MulticloudDbKey key, OperationOptions options);

    /**
     * Atomically set/replace supplied top-level fields, preserving omitted fields.
     * The shared client validates neutral values and update field/TTL limits before
     * calling this method, and requires {@link com.multiclouddb.api.Capability#PARTIAL_UPDATE}.
     * Providers must opt in only after implementing this contract; legacy provider
     * implementations are not delegated to when the capability is absent.
     *
     * @return non-null response with null result and available provider metadata
     * @throws MulticloudDbException with category NOT_FOUND if the key does not exist
     */
    OperationResponse<Void> update(ResourceAddress address, MulticloudDbKey key, Map<String, Object> fields, OperationOptions options);

    /**
     * Upsert (create or replace) a document.
     * @return non-null response with null result and available provider metadata
     */
    OperationResponse<Void> upsert(ResourceAddress address, MulticloudDbKey key, Map<String, Object> document, OperationOptions options);

    /**
     * Delete a document by key.
     * @return non-null response with null result, also when the key is absent
     */
    OperationResponse<Void> delete(ResourceAddress address, MulticloudDbKey key, OperationOptions options);

    /**
     * Execute a query and return a single page of results.
     * @return non-null response with a non-null page, including empty results,
     *         and non-null diagnostics containing available provider metadata
     */
    OperationResponse<QueryPage> query(ResourceAddress address, QueryRequest query, OperationOptions options);

    /**
     * Execute a query using a pre-translated portable expression.
     * Providers that support portable expressions should override this method.
     * Default implementation falls back to
     * {@link #query(ResourceAddress, QueryRequest, OperationOptions)}.
     *
     * @param address    the resource address
     * @param translated the translated query (provider-native syntax)
     * @param query      the original query request (for pageSize,
     *                   continuationToken)
     * @param options    operation options
     * @return non-null response with a non-null page, including empty results,
     *         and non-null diagnostics containing available provider metadata
     */
    default OperationResponse<QueryPage> queryWithTranslation(ResourceAddress address, TranslatedQuery translated,
            QueryRequest query, OperationOptions options) {
        return query(address, query, options);
    }

    /**
     * Return the set of capabilities supported by this provider.
     */
    CapabilitySet capabilities();

    /**
     * Return the provider id.
     */
    ProviderId providerId();

    // ── Change Feed (default UNSUPPORTED) ─────────────────────────────────────

    /**
     * Discover the current live partitions of the change feed for {@code address}.
     * <p>
     * Default implementation throws {@link MulticloudDbErrorCategory#UNSUPPORTED_CAPABILITY}.
     * Providers that declare {@link com.multiclouddb.api.Capability#CHANGE_FEED}
     * as supported MUST override this method.
     */
    default java.util.List<ChangeFeedCursor> listCursors(ResourceAddress address) {
        throw new MulticloudDbException(new MulticloudDbError(
                MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY,
                "Change feed is not supported by provider " + providerId().id(),
                providerId(),
                OperationNames.LIST_CURSORS,
                false,
                java.util.Map.of("capability", Capability.CHANGE_FEED)));
    }

    /**
     * Read one page of change events from {@code cursor}.
     * <p>
     * Default implementation throws {@link MulticloudDbErrorCategory#UNSUPPORTED_CAPABILITY}.
     * Providers that declare {@link com.multiclouddb.api.Capability#CHANGE_FEED}
     * as supported MUST override this method.
     */
    default ChangeFeedPage readChanges(ResourceAddress address, ChangeFeedCursor cursor,
                                       OperationOptions options) {
        throw new MulticloudDbException(new MulticloudDbError(
                MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY,
                "Change feed is not supported by provider " + providerId().id(),
                providerId(),
                OperationNames.READ_CHANGES,
                false,
                java.util.Map.of("capability", Capability.CHANGE_FEED)));
    }
}
