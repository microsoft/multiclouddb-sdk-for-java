// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.spi;

import com.multiclouddb.api.Capability;
import com.multiclouddb.api.CapabilitySet;
import com.multiclouddb.api.DocumentResult;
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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * SPI contract for a provider client that implements CRUD + query operations.
 * Provider adapters create instances of this interface.
 * Write inputs follow {@link com.multiclouddb.api.MulticloudDbClient}'s neutral
 * value contract. Implementations must not mutate or retain caller input after
 * return, and must detach returned data from retained native response state.
 * Point and query methods must return a non-null {@link OperationResponse} with non-null
 * diagnostics, including on an ordinary read miss or idempotent delete.
 * Native metadata may be unavailable; the public wrapper finalizes timing and outcome.
 */
public interface MulticloudDbProviderClient extends AutoCloseable {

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
     * Ensure a logical database exists, creating it if absent.
     * <p>
     * Default is a no-op — providers that have a native database concept override
     * this method.
     *
     * @param database the logical database name
     */
    default void ensureDatabase(String database) {
        // Default is no-op — providers that have a native database concept override
    }

    /**
     * Ensure a container (or table) exists within the given database, creating it
     * if absent.
     * <p>
     * Default is a no-op — providers override with their creation logic.
     *
     * @param address the database + collection identifying the container
     */
    default void ensureContainer(ResourceAddress address) {
        // Default is no-op — providers override with their creation logic
    }

    /**
     * Maximum time in seconds to wait for the thread pool to terminate after
     * {@code joinAndRethrow} has already drained all futures. In the normal path
     * this returns immediately; the timeout is a safety net for edge cases where a
     * task is still running despite the drain (e.g. stuck I/O).
     */
    int POOL_TERMINATION_TIMEOUT_SECONDS = 30;

    /**
     * Provision a full schema of databases and containers in parallel.
     * <p>
     * Default implementation creates all databases concurrently (Phase 1),
     * waits for completion, then creates all containers concurrently (Phase 2),
     * using a bounded thread pool (max 10 threads). Providers may override for
     * provider-specific optimisations.
     *
     * @param schema map of database name → list of collection/table names
     */
    default void provisionSchema(Map<String, List<String>> schema) {
        List<String> databases = new ArrayList<>(schema.keySet());
        List<ResourceAddress> containers = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : schema.entrySet()) {
            for (String collection : entry.getValue()) {
                containers.add(new ResourceAddress(entry.getKey(), collection));
            }
        }

        if (databases.isEmpty() && containers.isEmpty()) return;

        int parallelism = Math.min(databases.size() + containers.size(), 10);
        ExecutorService pool = Executors.newFixedThreadPool(parallelism);
        try {
            // Phase 1: databases in parallel
            CompletableFuture<?>[] dbFutures = databases.stream()
                    .map(db -> CompletableFuture.runAsync(() -> ensureDatabase(db), pool))
                    .toArray(CompletableFuture[]::new);
            joinAndRethrow(dbFutures);

            // Phase 2: containers in parallel
            CompletableFuture<?>[] containerFutures = containers.stream()
                    .map(addr -> CompletableFuture.runAsync(() -> ensureContainer(addr), pool))
                    .toArray(CompletableFuture[]::new);
            joinAndRethrow(containerFutures);
        } finally {
            pool.shutdown();
            try {
                // joinAndRethrow already drains all futures, so this returns immediately
                // in the normal path. The timeout is a safety net for stuck tasks.
                if (!pool.awaitTermination(POOL_TERMINATION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    pool.shutdownNow();
                }
            } catch (InterruptedException ie) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Waits for <em>all</em> futures to complete (regardless of individual failures),
     * then rethrows one of the failures as the primary exception with its original
     * error category preserved. All additional failures are attached as
     * {@linkplain Throwable#addSuppressed suppressed exceptions} so callers can
     * inspect every root cause if needed.
     *
     * <p>Each {@link CompletionException} wrapper is unwrapped before propagating, so
     * a {@link MulticloudDbException} thrown inside an async task retains its
     * structured {@code errorCategory} — it is not misclassified as
     * {@code PROVIDER_ERROR} by downstream catch blocks.
     *
     * <p><b>Note:</b> the "primary" failure is whichever task appears first in the
     * futures array, which reflects the order of {@code schema.keySet()} iteration
     * (map-order, not chronological failure order).
     */
    private static void joinAndRethrow(CompletableFuture<?>[] futures) {
        // Drain all futures (replacing failures with null) so every task finishes
        // before we inspect results. This prevents in-flight tasks from continuing
        // after we return on a partial failure.
        CompletableFuture.allOf(
                Arrays.stream(futures)
                        .map(f -> f.exceptionally(ex -> null))
                        .toArray(CompletableFuture[]::new)
        ).join();

        List<Throwable> failures = new ArrayList<>();
        for (CompletableFuture<?> f : futures) {
            if (f.isCompletedExceptionally()) {
                try {
                    f.join();
                } catch (CompletionException e) {
                    // Unwrap: recover the original exception thrown inside the async task
                    failures.add(e.getCause() != null ? e.getCause() : e);
                }
            }
        }

        if (failures.isEmpty()) return;

        // First failure is the primary; all others are attached as suppressed
        Throwable primary = failures.get(0);
        for (int i = 1; i < failures.size(); i++) {
            primary.addSuppressed(failures.get(i));
        }

        if (primary instanceof RuntimeException) throw (RuntimeException) primary;
        if (primary instanceof Error) throw (Error) primary;
        // Checked exception from inside a future: wrap with PROVIDER_ERROR to stay
        // consistent with how all other unexpected exceptions are handled in the SDK.
        throw new MulticloudDbException(
                new MulticloudDbError(
                        MulticloudDbErrorCategory.PROVIDER_ERROR,
                        "Unexpected checked exception in provisionSchema: " + primary.getMessage(),
                        null,
                        "provisionSchema",
                        false,
                        Map.of("exceptionType", primary.getClass().getName())),
                primary);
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
