// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import com.multiclouddb.api.changefeed.ChangeFeedCursor;
import com.multiclouddb.api.changefeed.ChangeFeedPage;
import com.multiclouddb.api.changefeed.CursorExpiredException;

import java.util.List;
import java.util.Map;

/**
 * Portable client interface for CRUD + query operations across cloud database
 * providers.
 * <p>
 * All operations use a provider-neutral <strong>synchronous</strong> contract.
 * Provider selection is configuration-only — no code changes are required to
 * switch providers. Async APIs are out of scope for v1.
 * <p>
 * There are no code-level escape hatches. Diagnostics and provider-specific
 * opt-ins are controlled via {@link MulticloudDbClientConfig} only.
 * Completed operations expose common diagnostics through {@link OperationResponse},
 * {@link ChangeFeedPage}, or a typed {@link MulticloudDbException}.
 * Existing ordinary Java validation exceptions retain their behavior.
 *
 * <h2>Document values and ownership</h2>
 * The document Map passed to create, update, or upsert may contain supported
 * neutral Maps, Lists and scalar values. A null root or unsupported value is
 * rejected with {@code INVALID_REQUEST} before native I/O; empty Maps are valid
 * for create/upsert, and nested nulls are valid for all writes.
 * Applications map their objects explicitly.
 * <p>
 * Numeric document inputs must be exactly Integer, Long or Double. Integers
 * must lie within [-9007199254740991, 9007199254740991], inclusive. Double must
 * be finite and zero or have absolute value within [1E-130, 9007199254740991],
 * inclusive. Negative zero is allowed without a sign-preservation guarantee.
 * The same rules apply to nested values; violations fail with non-retryable
 * {@code INVALID_REQUEST} before provider I/O without implicit conversion.
 * These write rules do not restrict query inputs, reads, feeds or cursor callbacks.
 * Existing readable documents may be rejected when written back.
 * <p>
 * Numeric input acceptance does not promise original Java subtypes or exact decimal scale.
 * Consider String representations when exact large integers or decimal precision
 * are required; this changes numeric sorting and aggregation semantics.
 * See the <a href="https://microsoft.github.io/multiclouddb-sdk-for-java/guide/#supported-values-and-numeric-precision">numeric
 * bounds, migration guidance and supported values</a> before selecting field representations.
 * <p>
 * Callers must not mutate the input Map or its nested containers during the
 * entire synchronous call, including retries. The SDK does not mutate caller
 * data or retain it after the call returns. Write validation permits at most
 * 32 nested Map/List levels below the root Map (depth zero), including empty
 * containers. Native SDKs/services enforce size limits; passing input validation
 * does not guarantee storage success.
 * Returned point-read and feed data is detached and mutable; queries retain
 * the ownership contract of {@link QueryPage}.
 */
public interface MulticloudDbClient extends AutoCloseable {

    /**
     * Insert a new document. Fails if a document with the same key already exists.
     *
     * @param address  target database + collection
     * @param key      document key
     * @param document document payload
     * @param options  operation options (timeout, etc.)
     * @throws MulticloudDbException with category CONFLICT if the key already exists
     */
    OperationResponse<Void> create(ResourceAddress address, MulticloudDbKey key, Map<String, Object> document, OperationOptions options);

    /**
     * Insert a new document using default options. Fails if key already exists.
     */
    default OperationResponse<Void> create(ResourceAddress address, MulticloudDbKey key, Map<String, Object> document) {
        return create(address, key, document, OperationOptions.defaults());
    }

    /**
     * Read a document by key.
     *
     * @param address target database + collection
     * @param key     document key
     * @param options operation options; set {@link OperationOptions#includeMetadata()} to
     *                {@code true} to request provider write-metadata
     * @return a non-null response; result is null and outcome is NOT_FOUND on absence
     */
    OperationResponse<DocumentResult> read(ResourceAddress address, MulticloudDbKey key, OperationOptions options);

    /**
     * Read a document by key, using default options.
     */
    default OperationResponse<DocumentResult> read(ResourceAddress address, MulticloudDbKey key) {
        return read(address, key, OperationOptions.defaults());
    }

    /**
     * Atomically set or replace supplied literal top-level fields on an existing
     * document, preserving omitted fields. Nested Maps and Lists replace their
     * entire field value; this is not a recursive merge. Null is a stored value,
     * not a deletion. Dots, slashes and tildes in names are literal, not paths.
     * <p>
     * Requires {@link Capability#PARTIAL_UPDATE}, currently supported by Cosmos
     * and DynamoDB, not Spanner. Missing declarations are treated as unsupported.
     * Accepted updates use one native write with no pre-read or read/merge.
     * Native size limits apply to the resulting item; input validation does not
     * guarantee identical native size acceptance. Existing TTL expiry timing is
     * provider-dependent; do not use this operation when fixed absolute expiry
     * must be preserved.
     *
     * @param address  target database + collection
     * @param key      document key
     * @param fields   1 to 10 fields; names must be non-blank and at most 50,000
     *                 UTF-8 bytes. Case-insensitive id, partitionKey, sortKey,
     *                 ttl, ttlExpiry, data and underscore-prefixed names are reserved.
     * @param options  operation options; ttlSeconds must be null
     * @return a non-null response with no result body and the write diagnostics
     * @throws MulticloudDbException with category NOT_FOUND if the key does not exist
     * @throws MulticloudDbException with category INVALID_REQUEST for invalid input
     * @throws MulticloudDbException with category UNSUPPORTED_CAPABILITY if unsupported
     */
    OperationResponse<Void> update(ResourceAddress address, MulticloudDbKey key, Map<String, Object> fields, OperationOptions options);

    /**
     * Partially update an existing document using default options.
     * @see #update(ResourceAddress, MulticloudDbKey, Map, OperationOptions)
     */
    default OperationResponse<Void> update(ResourceAddress address, MulticloudDbKey key, Map<String, Object> fields) {
        return update(address, key, fields, OperationOptions.defaults());
    }

    /**
     * Upsert (create or replace) a document identified by key.
     *
     * @param address  target database + collection
     * @param key      document key
     * @param document document payload
     * @param options  operation options (timeout, etc.)
     */
    OperationResponse<Void> upsert(ResourceAddress address, MulticloudDbKey key, Map<String, Object> document, OperationOptions options);

    /**
     * Upsert (create or replace) a document identified by key, using default
     * options.
     */
    default OperationResponse<Void> upsert(ResourceAddress address, MulticloudDbKey key, Map<String, Object> document) {
        return upsert(address, key, document, OperationOptions.defaults());
    }

    /**
     * Delete a document by key.
     * <p>
     * Idempotent: deleting a key that does not exist is a silent no-op on every
     * provider. This is the LCD across Cosmos (404 swallowed), DynamoDB
     * ({@code DeleteItem} naturally no-ops) and Spanner ({@code Mutation.delete}
     * naturally no-ops).
     * <p>
     * Callers that need to detect whether a key exists should use
     * {@link #read(ResourceAddress, MulticloudDbKey, OperationOptions)} — it
     * returns a response with null result on every provider when the key does not exist, and
     * does not mutate state. {@code update()} also throws {@code NOT_FOUND} on
     * a missing key on supporting providers, but it modifies supplied fields on
     * a hit, so it is not a safe pure existence probe.
     *
     * @param address target database + collection
     * @param key     document key
     * @param options operation options
     * @throws MulticloudDbException for any provider error; a missing key is
     *         silently ignored and does not throw
     */
    OperationResponse<Void> delete(ResourceAddress address, MulticloudDbKey key, OperationOptions options);

    /**
     * Delete a document by key, using default options.
     */
    default OperationResponse<Void> delete(ResourceAddress address, MulticloudDbKey key) {
        return delete(address, key, OperationOptions.defaults());
    }

    /**
     * Execute a query and return a single page of results.
     *
     * @param address target database + collection
     * @param query   query request (expression, parameters, page size, continuation
     *                token)
     * @param options operation options
     * @return a non-null response containing a non-null page (also when empty)
     *         with optional continuation token, and non-null operation diagnostics
     */
    OperationResponse<QueryPage> query(ResourceAddress address, QueryRequest query, OperationOptions options);

    /**
     * Execute a query using default options.
     * @return a non-null response containing a non-null page and operation diagnostics
     */
    default OperationResponse<QueryPage> query(ResourceAddress address, QueryRequest query) {
        return query(address, query, OperationOptions.defaults());
    }

    /**
     * Discover capabilities supported by the current provider.
     */
    CapabilitySet capabilities();

    /**
     * Ensure a logical database exists, creating it if it does not already exist.
     * <p>
     * This is an idempotent operation — if the database already exists the call
     * succeeds silently. Use this at application startup to guarantee the required
     * databases are in place before performing data operations.
     * <p>
     * For providers without a native database concept (e.g., DynamoDB), this is a
     * no-op.
     * <p>
     * <b>Permission note:</b> this operation uses each provider's standard
     * data-plane SDK and is subject to the caller's runtime permissions. When
     * the caller lacks sufficient permissions (e.g., Cosmos DB data-plane RBAC
     * without a control-plane role), the SDK throws a
     * {@link MulticloudDbException} with category {@code PERMISSION_DENIED}.
     * Provision the database out-of-band (portal, CLI, IaC) if needed.
     *
     * @param database the logical database name to create if absent
     * @throws MulticloudDbException with category {@code PERMISSION_DENIED} when
     *                               the caller lacks permissions, or
     *                               {@code CONFLICT} / {@code INTERNAL_ERROR} for
     *                               other failures
     */
    OperationResponse<Void> ensureDatabase(String database);

    /**
     * Ensure a container (table) exists within the given database, creating it if
     * it does not already exist.
     * <p>
     * This is an idempotent operation — if the container already exists the call
     * succeeds silently. Use this at application startup to guarantee the required
     * containers are in place before performing data operations.
     * <p>
     * Containers are always created with the SDK's standard schema conventions
     * (partition key path {@code /partitionKey}, sort key column {@code sortKey}).
     *
     * @param address the database + collection identifying the container to create
     *                if absent
     * @throws MulticloudDbException if the creation fails for a reason other than
     *                               the resource already existing
     */
    OperationResponse<Void> ensureContainer(ResourceAddress address);

    /**
     * Provision a full schema of databases and containers in a single call.
     * <p>
     * Equivalent to calling {@link #ensureDatabase} for every database key and
     * {@link #ensureContainer} for every collection, but executes both phases in
     * parallel using a bounded thread pool (max 10 threads) for efficiency.
     * <p>
     * All operations are idempotent — existing resources are left unchanged.
     * Use this at application startup to guarantee the entire required schema is
     * in place before performing data operations.
     *
     * @param schema map of database name → list of collection/table names to ensure
     * @throws MulticloudDbException if any database or container creation fails
     */
    OperationResponse<Void> provisionSchema(java.util.Map<String, java.util.List<String>> schema);

    // ── Change Feed ────────────────────────────────────────────────────────────
    // Portable pull-based change feed across Cosmos, DynamoDB, and Spanner.
    // See docs/guide.md "Change Feeds" chapter for the multi-thread patterns
    // these primitives compose into. Three primitives, no inversion of control,
    // no managed parallelism in v1.

    /**
     * Discover the current live partitions of the change feed for {@code address}.
     * <p>
     * Returns one {@link ChangeFeedCursor} per provider-side partition that exists
     * <em>at the moment of the call</em>, each positioned at the live tip of its
     * partition — no events that occurred before {@code listCursors} returns are
     * surfaced.
     * <p>
     * <b>This is the partition-discovery primitive.</b> Distribute the returned
     * cursors across worker threads / processes for parallel consumption. Re-call
     * periodically to detect topology changes — new cursors appear after a split,
     * existing cursors go {@linkplain ChangeFeedPage#isTerminal() terminal} after
     * a merge.
     * <p>
     * Cursors are <em>independent</em> — concurrent {@code readChanges} calls on
     * different cursors do not interfere. Do not, however, share a single cursor
     * across threads.
     *
     * @param address target database + collection
     * @return a response containing one cursor per partition; result is never null or empty for a
     *         provider that has provisioned change feed; ordered as the
     *         provider reports partitions (no portable ordering guarantee).
     * @throws MulticloudDbException with category
     *         {@link MulticloudDbErrorCategory#UNSUPPORTED_CAPABILITY} if the
     *         provider does not support change feed (see
     *         {@link Capability#CHANGE_FEED}); other categories for transient or
     *         permanent provider failures.
     */
    OperationResponse<List<ChangeFeedCursor>> listCursors(ResourceAddress address);

    /**
     * Read one page of change events from the given cursor.
     * <p>
     * Each call returns a {@link ChangeFeedPage} containing zero or more
     * {@link com.multiclouddb.api.changefeed.ChangeEvent}s plus a forward-only
     * {@link ChangeFeedPage#nextCursor() nextCursor} that you must use for the
     * next call. The token encoded inside {@code nextCursor} has a fresh
     * issued-at timestamp — the client-side 24-hour age clock resets on every
     * successful page, so a continuously reading worker never observes the
     * client-side expiry.
     * <p>
     * Provider-side topology changes are absorbed transparently inside this
     * call where the provider supports it — a worker holding a cursor across a
     * split continues to receive events from <em>all</em> child partitions
     * through the returned {@code nextCursor}. Re-call {@link #listCursors} to
     * <em>gain</em> parallelism after a split (the children become distinct
     * cursors).
     *
     * @param address target database + collection (must match the
     *                cursor's resource binding, if any)
     * @param cursor  the cursor to read from. For a freshly minted
     *                {@link ChangeFeedCursor#now()} sentinel, the SDK starts at
     *                the live tip of {@code address} and binds the returned
     *                {@code nextCursor} to {@code address}.
     * @return a page; never {@code null}.
     * @throws CursorExpiredException if the cursor's token is older than the
     *         24-hour portable baseline, the provider has trimmed the cursor's
     *         events, or the cursor was minted for a different provider or
     *         resource.
     * @throws MulticloudDbException with category
     *         {@link MulticloudDbErrorCategory#UNSUPPORTED_CAPABILITY} if the
     *         provider does not support change feed; other categories for
     *         transient or permanent provider failures.
     */
    ChangeFeedPage readChanges(ResourceAddress address, ChangeFeedCursor cursor);

    /**
     * Read one page of change events using the supplied operation options.
     * <p>
     * <b>v1 note:</b> no built-in provider currently honours any field of
     * {@code options} on the change-feed path — {@link OperationOptions#timeout()}
     * in particular is <em>not</em> enforced. The parameter exists for forward
     * compatibility (so providers can opt into per-page timeouts or other
     * controls without an SPI change), and so callers can mint a single
     * {@link OperationOptions} value reused across the CRUD and change-feed
     * surfaces. Pass {@link OperationOptions#defaults()} if you have no
     * specific request to make.
     */
    ChangeFeedPage readChanges(ResourceAddress address, ChangeFeedCursor cursor,
                               OperationOptions options);

    /**
     * Get the provider ID for this client.
     */
    ProviderId providerId();
}
