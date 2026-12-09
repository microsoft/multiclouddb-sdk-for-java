# Portable API Surface

The Multicloud DB SDK exposes common API entry points across Azure Cosmos DB,
Amazon DynamoDB, and Google Cloud Spanner.

For point-write operations (`create`, `update`, and `upsert`), provide the data to store as a `Map<String, Object>`. The SDK refers to this data as a **document**. You can use a serializer such as Jackson to convert your application objects into this Map representation before passing them to the SDK.

The SDK does not normalize every native payload shape or numeric representation; see
[Payload and numeric limitations](#payload-and-numeric-limitations).
Some providers offer additional
capabilities (e.g., `CROSS_PARTITION_QUERY`, `ORDER_BY`, `LIKE`); use
`client.capabilities()` to discover what the current provider supports.

---

## What Works Everywhere

The operations below have common entry points. Native schema/size constraints
and the serialization limitations documented below still apply; successful
structural validation is not a storage-success guarantee.

### CRUD Operations

| Operation | Description |
|-----------|-------------|
| **Create** | Insert a new document (fails if the key already exists) |
| **Read** | Point-read by partition key + sort key |
| **[Update](guide.md#partial-update)** | Changes only the supplied fields (`PARTIAL_UPDATE`). A missing item fails with `NOT_FOUND` on Cosmos DB and DynamoDB; Spanner fails with `UNSUPPORTED_CAPABILITY`. |
| **Upsert** | Create or replace - always succeeds |
| **Delete** | Remove by key (idempotent on missing); `read()` returns a non-null response with null result and `NOT_FOUND` to detect absence |

### Query - Portable Expression DSL

Write a WHERE-clause filter once. The SDK translates it to the native query
language of whichever provider is configured - Cosmos SQL, DynamoDB PartiQL,
or Spanner GoogleSQL.

| Feature | Operators / Functions | Example |
|---------|----------------------|---------|
| Comparison | `=`, `!=`, `<`, `>`, `<=`, `>=` | `status = 'active'` |
| Logical | `AND`, `OR`, `NOT` | `age > 18 AND active = true` |
| String functions | `STARTS_WITH`, `CONTAINS` | `STARTS_WITH(name, 'A')` |
| Field introspection | `FIELD_EXISTS` | `FIELD_EXISTS(metadata)` |
| Length functions | `STRING_LENGTH`, `COLLECTION_SIZE` | `STRING_LENGTH(name) > 3` |
| Named parameters | `@paramName` | `price > @minPrice` |

```java
QueryRequest query = QueryRequest.builder()
    .expression("STARTS_WITH(name, @prefix) AND age >= @minAge")
    .parameter("prefix", "J")
    .parameter("minAge", 21)
    .maxPageSize(50)
    .build();

QueryPage page = client.query(address, query).result();
```

### Pagination

| Feature | Description |
|---------|-------------|
| **Cursor-based paging** | Continuation-token pagination across all providers |
| **Page size control** | `maxPageSize` to limit results per page |

### Data Management

| Feature | Description |
|---------|-------------|
| **Schema provisioning** | Outside the SDK: use provider CLIs, native SDKs, or IaC before runtime; see [required schemas](guide.md#provisioning-resources-outside-the-sdk) |
| **Transactions** | Multi-document transactional operations |
| **Batch operations** | Batch read/write for throughput efficiency |
| **Strong consistency** | Strongly-consistent reads |
| **Change feed** | Temporarily disabled on all built-in providers; API retained — see [Change Feeds](guide.md#change-feeds) |

### Diagnostics & Error Handling

| Feature | Description |
|---------|-------------|
| **Structured diagnostics** | Latency, request charge, and provider correlation IDs per operation |
| **Portable error categories** | All provider exceptions mapped to `MulticloudDbErrorCategory` |
| **Capability introspection** | `client.capabilities()` reports what the current provider supports |

---

## Portable Error Mapping

All provider exceptions are mapped to portable `MulticloudDbErrorCategory` values.
The raw HTTP or gRPC status code is also available via `error.statusCode()`.

| Category  | Cosmos DB  | DynamoDB  | Spanner  |
|-----------|------------|-----------|----------|
| `INVALID_REQUEST`  | HTTP 400, 413  | ValidationException, HTTP 400 fallback  | INVALID_ARGUMENT, FAILED_PRECONDITION  |
| `AUTHENTICATION_FAILED`  | HTTP 401  | Credential resolution failure, UnrecognizedClientException, known token/signature errors, HTTP 401/403 fallback  | UNAUTHENTICATED  |
| `AUTHORIZATION_FAILED`  | HTTP 403  | AccessDeniedException  | PERMISSION_DENIED  |
| `NOT_FOUND`  | HTTP 404  | ResourceNotFoundException, HTTP 404; update existence-condition failure | NOT_FOUND  |
| `CONFLICT` (409 - duplicate key)  | HTTP 409  | `ConditionalCheckFailedException` from `create()` - `attribute_not_exists` guard fails when the item already exists  | ALREADY_EXISTS  |
| `CONFLICT` (412 - precondition)  | HTTP 412  | Other native conditional failures¹ | ABORTED  |
| `THROTTLED`  | HTTP 429  | ProvisionedThroughputExceededException, ThrottlingException  | RESOURCE_EXHAUSTED  |
| `TRANSIENT_FAILURE`  | HTTP 449, 500, 502, 503  | Socket timeouts/connection failures, HTTP 500/502/503  | UNAVAILABLE, natively retryable INTERNAL transport failures  |
| `PERMANENT_FAILURE`  | -  | ItemCollectionSizeLimitExceededException  | -  |
| `UNSUPPORTED_CAPABILITY`  | HTTP 400 with AVAD-not-enabled fingerprint (`providerDetails.reason="avad_not_enabled"`)  | `InvalidArgumentException` / `ResourceNotFoundException` for streams not enabled (`reason="stream_not_enabled"`)  | UNIMPLEMENTED, plus change-stream-not-provisioned (`reason="stream_not_enabled"`)  |
| `CURSOR_EXPIRED` (change-feed) | HTTP 410 GONE (`reason="PROVIDER_TRIMMED"`)  | `TrimmedDataAccessException` (`reason="PROVIDER_TRIMMED"`), `ExpiredIteratorException` (`reason="ITERATOR_EXPIRED"`)  | `INVALID_ARGUMENT` / `OUT_OF_RANGE` / `NOT_FOUND` for partition outside retention (`reason="PROVIDER_TRIMMED"`)  |
| `PROVIDER_ERROR`  | Other  | Other  | Non-retryable INTERNAL, other unmapped errors  |

`retryable()` is a per-failure hint, not a category lookup or a guarantee of
safe replay. In particular, Spanner `RESOURCE_EXHAUSTED` remains `THROTTLED`:
ordinary failures with no positive server retry delay have a false hint, while
those with a positive delay have a true hint. A missing delay alone does not
identify the cause. See [Error Handling](guide.md#error-handling) before retrying writes.

**Behavior change for existing callers:** DynamoDB CRUD and query operations
now classify socket timeouts and connection resets as `TRANSIENT_FAILURE` (true)
and failures resolving the default AWS credentials as `AUTHENTICATION_FAILED`
(false), instead of the undifferentiated `PROVIDER_ERROR` (false). Neither has
an HTTP status. For service responses, `ExpiredTokenException`,
`MissingAuthenticationTokenException`, `IncompleteSignatureException`, and
`InvalidSignatureException` now select `AUTHENTICATION_FAILED` rather than
`INVALID_REQUEST` on HTTP 400; the raw status and false hint are unchanged.
Spanner `INTERNAL` failures that the native SDK marks retryable now select
`TRANSIENT_FAILURE` instead of `PROVIDER_ERROR`, with the same true hint and
gRPC status 13. Review application error handlers, retry policies, and metrics
that branch on these values; no Java signature changed.

Document size limits depend on the provider. The SDK does not check payload size before sending a write. If a write fails because the payload is too large, reduce the payload or split the data across multiple documents before retrying; retrying the same payload will not resolve the error.

Do not rely on the error category alone to identify size failures. Cosmos HTTP 413 maps to non-retryable `INVALID_REQUEST` wherever it reaches the common Cosmos error mapper; DynamoDB and Spanner size failures may also appear as `INVALID_REQUEST`. Check the native status and error details to identify the cause.

Cosmos HTTP 413 previously mapped to `PROVIDER_ERROR`. This category change can
affect application switches, metrics and custom retry policies. The native
status, message, cause, provider details and diagnostics are preserved, and
`retryable` remains false. Other Cosmos status mappings are unchanged.

> ¹ The portable API does not expose ETag-based conditional writes.

## Payload and numeric limitations

Point reads return `OperationResponse<DocumentResult>` with a null result for a
missing item. The contained DocumentResult's Map payload
and provider-produced feed Maps/Lists are detached and mutable. QueryPage copies
only the list and top-level row Maps as read-only containers. See
[ownership](guide.md#input-and-result-ownership) and
[field visibility](guide.md#system-property-stripping).

`ChangeEvent.data()` returns null when no payload is available. If it returns an empty Map, the event contains no document fields; this does not necessarily mean the stored document was empty.
Spanner capture mode affects availability.

**Known SDK portability issue:** Spanner restores SDK-encoded nested Map/List
fields on point reads and queries, but change-feed payloads currently expose
those fields as Strings containing the internal `\u0001mcdb:json:` prefix and JSON.
This is an SDK decoding bug, not an accepted provider limitation. The planned
correction will consistently restore SDK-marked Map/List values while preserving
literal user strings, including escaped marker-looking strings, and add
point-read/query/feed parity regressions. It is not implemented yet.
This concerns the values and types of included fields, not whether an image is
available or complete. See [the known issue details](guide.md#known-spanner-nested-value-decoding-issue).

Numeric values may be stored or returned differently across providers. Do not assume that a value will retain its original Java numeric type or precision. Verify round-trip behavior for the providers and operations your application uses.

If exact numeric representation is required and database-side numeric operations are not needed, consider storing the value as a String and parsing it in your application. String storage changes sorting, filtering, and aggregation semantics.

See [numeric guidance](guide.md#supported-values-and-numeric-precision) for representation choices and [provider mapping and serialization](guide.md#provider-mapping-and-serialization) for current provider-specific limitations.

**Breaking write restriction:** create/update/upsert document numbers must be
exactly Integer, Long or Double. Integers must be within inclusive
`[-9007199254740991, 9007199254740991]`; Double must be finite and zero or have
inclusive absolute magnitude `[1E-130, 9007199254740991]`. Both signs of zero are
accepted without a sign-preservation promise. Violations, including previously
accepted Byte/Short/Float/BigInteger/BigDecimal writes, fail with non-retryable
`INVALID_REQUEST` before provider I/O. There is no automatic conversion.
These bounds do not apply to reads, query inputs/results, feeds or cursor
callbacks; reading an existing document does not guarantee it can be written
back unchanged. See [migration guidance](guide.md#supported-values-and-numeric-precision).

Spanner does not apply metadata-driven INT64 conversion. DynamoDB now reads
decimal and exponent `N` tokens as Double, while plain integers still use
Integer then Long. Plain integer overflow, high-precision decimal limitations
and native `NS` conversion are not repaired. Spanner retains column-sensitive
numeric/null mappings. See also
[Spanner stored-data compatibility](guide.md#spanner-json-unicode-compatibility).

## Change-Feed History Retention

Change Feed is temporarily disabled pending
[microsoft/multiclouddb-sdk-for-java#134](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/134).
All built-in providers report both `CHANGE_FEED` and
`EXTENDED_CHANGE_FEED_HISTORY` unsupported. Public client and direct provider
feed calls fail with `UNSUPPORTED_CAPABILITY` before feed I/O.

The API types, cursor codecs, configuration and reader implementations remain
available; no source/binary API is removed by this gate. Existing feed consumers
must stop calling the disabled operations or remain on the earlier release.
An extended-retention opt-in fails at client construction with
`reason=extended_retention_unavailable`, including direct provider construction.
No feed reader/Streams client is initialized. All resources and feed settings
must be provisioned outside the SDK. Existing native resources are
untouched. The [guide](guide.md#change-feeds) retains the implementation details
for future re-enablement; its retention examples are not currently executable.

## Default Sort-Key Ordering

All Cosmos DB and DynamoDB query paths return results sorted by the document's
sort key ascending.

> **Design note:** The default `ORDER BY` is applied to **all** Cosmos queries
> (both partition-scoped and cross-partition), not just partition-scoped ones.
> This gives the strongest consistency guarantee: every query, on every provider,
> returns items sorted by sort key. The early PR description mentioned
> partition-scoped only as a starting point; the final implementation was
> intentionally broadened to cover all queries.

### Cosmos DB

Cosmos DB appends `ORDER BY c.id ASC` to every query that does not already carry
an explicit `ORDER BY` clause (and is not an aggregate / `GROUP BY` query). This
is applied server-side, so the order is globally consistent across all pages.

> **⚠️ Custom indexing policy - composite index required**
> If your Cosmos container uses a **custom indexing policy** that does not include
> a composite index on `(filterField ASC, id ASC)`, Cosmos DB will throw a
> `400 Bad Request` at runtime for cross-partition queries that combine `WHERE` and
> the default `ORDER BY c.id ASC`. The default indexing policy includes all paths
> and supports this automatically. If you have tuned your indexing policy, add the
> composite index for every field you filter on:
> ```json
> { "compositeIndexes": [ [{ "path": "/filterField", "order": "ascending" },
>                          { "path": "/id", "order": "ascending" }] ] }
> ```
>
> **⚠️ RU cost**
> Appending `ORDER BY c.id ASC` to all Cosmos queries incurs an additional RU
> charge versus unordered queries, proportional to result-set size. This cost is
> the price of cross-provider consistency and is expected behavior.
>
> **⚠️ Aggregates and GROUP BY**
> Cosmos DB rejects `ORDER BY` on aggregate expressions (`COUNT`, `SUM`, `MIN`,
> `MAX`, `AVG`) and `GROUP BY` queries. The SDK automatically detects these patterns
> and omits the default `ORDER BY` for them.

### DynamoDB

DynamoDB results are sorted in memory per page after fetching (client-side).
Within a single page, items are returned sorted by sort key ascending.
For multi-page scans the overall order across pages is determined by DynamoDB's
internal token-based traversal, not sort key - this is a known limitation.

### Spanner

The Spanner provider does not yet implement default sort-key ordering.
Consumers relying on consistent cross-provider sort behavior should not use
the Spanner provider until this gap is addressed.

> **Tracking**: A follow-up issue will be filed to implement default sort-key
> ordering for the Spanner provider. Until resolved, do not mix Spanner with
> Cosmos or DynamoDB in conformance-sensitive workloads.

## Escape Hatch Policy

The SDK does not expose a `nativeClient()` method. Direct access to the
underlying provider client is intentionally omitted to enforce portability
guarantees - code written against the SDK must remain switchable between
providers by configuration alone.
