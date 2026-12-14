# Data Model: Multicloud DB SDK

This is a technology-agnostic model for the portable contract.

## Entities

### Provider
Represents the selected backend database provider.

Fields:
- `id`: enum/string (e.g., `cosmos`, `dynamo`, `spanner`)
- `display_name`: string
- `version`: optional string (provider SDK version / service API version as available)

### ClientConfig
Configuration required to select a provider and connect/authenticate.

Fields:
- `provider`: Provider id
- `connection`: provider-specific connection settings (endpoint/region/project/instance/database)
- `auth`: provider-specific authentication settings (credential chain, profile names, tenant ids, etc.)
- `options`: portable options (timeouts, retry policy)
- `feature_flags`: optional provider-specific opt-in toggles (must be explicit and portability-impacting)

### ResourceAddress
Portable addressing of the target logical storage.

Fields:
- `database`: string (or equivalent top-level namespace)
- `collection`: string (container/table)

Validation:
- must be non-empty strings

### Key
Portable representation of the minimum key material.

Fields:
- `partitionKey`: string (required — the distribution/hash key that determines data placement)
- `sortKey`: optional string (the item identifier/range key within a partition)
- `components`: optional map/list for composite keys

Validation:
- must include all key parts required by the configured provider and target collection schema

### Document
Object-shaped `Map<String, Object>` data, not a shipped Document class.
Write values are string-keyed Maps, Lists, Strings, Booleans, null and exactly
Integer, Long or Double. Integers must be within the inclusive interval
[-9007199254740991, 9007199254740991]. Double must be finite and zero or have
inclusive absolute magnitude [1E-130, 9007199254740991]. Negative zero is
accepted without a sign-preservation guarantee. Apply the same numeric bounds
to nested Maps/Lists without normalization or coercion.
Reject cycles, invalid keys and unsupported Java objects;
shared acyclic subtrees are valid. Missing keys differ from present nulls.
New write restrictions do not apply to query inputs, existing read/query/feed
values or cursor callbacks. A readable document may fail subsequent write
validation. Dynamo decimal/exponent N tokens decode to Double; plain integers
remain Integer/Long, with overflow unsupported. Exact decimal scale and
identical Java numeric subtypes are not guaranteed.
Write nesting permits at most 32 Map/List
levels below the root Map (depth zero), counting empty containers but not scalars.
Native SDKs/services enforce size; no common byte estimate is imposed.

Applications map DTOs explicitly without an SDK mapping interface. Inputs must
not be mutated during the synchronous call; the SDK neither mutates nor retains
them after return. Point-read/feed containers are detached and mutable.
QueryPage retains shallow read-only Maps/list with nested mutability.
`ChangeEvent.data()` is Object: null means no available payload, a non-null empty
Map is a payload without fields, and null-valued Map entries are preserved.
Applications check `data() != null`; top-level explicit null has no independent
state, and no presence boolean/accessor/constructor argument is exposed.
Key/type/timestamp/provider event ID remain valid even without a payload.
Dynamo uses native image-presence flags, Spanner considers capture mode and
modification type before treating `{}` as a collected image, and Cosmos retains
empty bodies and envelope identity fallback without exposing a missing AVAD image
as the envelope. Existing numeric conversion and Spanner field filtering remain.
See [mapping and migration](../../docs/guide.md#application-owned-mapping).

### Query
Portable query request.

Fields:
- `expression`: portable query expression string (SQL-subset WHERE clause syntax)
- `nativeExpression`: provider-specific expression string (mutually exclusive with `expression`)
- `parameters`: key/value collection (named `@paramName` → value)
- `page_size`: optional int
- `continuation_token`: optional string

Validation:
- exactly one of `expression` or `nativeExpression` must be set (or both null for full scan)
- if `expression` is set, it must be valid portable syntax
- all `@paramName` references in the expression must have corresponding entries in `parameters`

### Expression (AST)
Sealed type hierarchy representing a parsed portable expression.

Variants:
- `ComparisonExpression`: field op value (where op is `=`, `<>`, `<`, `>`, `<=`, `>=`)
- `LogicalExpression`: left AND/OR right
- `NotExpression`: NOT child
- `FunctionCallExpression`: portable function with arguments (e.g., `starts_with(field, value)`)
- `InExpression`: field IN (value1, value2, ...)
- `BetweenExpression`: field BETWEEN low AND high

Supporting types:
- `FieldRef`: field name string (supports single-level dot notation, e.g., `address.city`)
- `Literal`: typed literal value (string, number, boolean, null)
- `Parameter`: `@paramName` reference resolved from the parameters map
- `ComparisonOp`: enum (EQ, NE, LT, GT, LE, GE)
- `LogicalOp`: enum (AND, OR)
- `PortableFunction`: enum (STARTS_WITH, CONTAINS, FIELD_EXISTS, STRING_LENGTH, COLLECTION_SIZE)

### ExpressionTranslator
SPI interface for translating Expression AST to provider-native query string.

Fields/methods:
- `translate(expression, parameters, resourceAddress)` → `TranslatedQuery` (native string + bound parameters)
- `supportedCapabilities()` → set of query-related Capability names

Implementations:
- `CosmosExpressionTranslator`: AST → Cosmos SQL WHERE clause (adds `c.` prefix to fields, keeps `@param` names)
- `DynamoExpressionTranslator`: AST → DynamoDB PartiQL WHERE clause (double-quotes table name, converts `@param` to positional `?`)
- `SpannerExpressionTranslator`: AST → Spanner GoogleSQL WHERE clause (bare field names, keeps `@param` names)

### NativeExpression
A tagged wrapper indicating the expression should be passed through to the provider without translation.

Fields:
- `text`: the raw provider-specific expression string
- `targetProvider`: optional provider id (for documentation/validation)

### TranslatedQuery
Result of expression translation.

Fields:
- `nativeExpression`: the translated expression string in provider-native syntax
- `boundParameters`: parameters in the format expected by the provider (named or positional)
- `fullStatement`: optional complete SQL statement (e.g., `SELECT * FROM c WHERE ...` for Cosmos)

### QueryPage
Single data-only page of results, returned inside `OperationResponse<QueryPage>`.

Fields:
- `items`: list of `Map<String, Object>` rows; nested scalar/array values are valid
- `continuation_token`: optional string

`hasMore()` derives from the optional continuation token. The page has no
diagnostics field, accessor, three-argument constructor, or `withDiagnostics()`.
Use `response.diagnostics()` for timing, outcome, item count and available
provider metadata. Empty results still return a non-null page and may have a token.

### Capability
Named feature/behavior that may be supported or not.

Fields:
- `name`: string
- `supported`: bool
- `notes`: optional string

Well-known query capabilities:
- `PORTABLE_QUERY_EXPRESSION`: provider supports portable expression translation (all providers)
- `LIKE_OPERATOR`: supports `LIKE` pattern matching (Cosmos, Spanner)
- `ORDER_BY`: supports `ORDER BY` in queries (Cosmos, Spanner)
- `ENDS_WITH`: supports `ends_with()` function (Cosmos, Spanner)
- `REGEX_MATCH`: supports regex pattern matching (Cosmos, Spanner)
- `CASE_FUNCTIONS`: supports `LOWER()`/`UPPER()` functions (Cosmos, Spanner)

### PortabilityWarning
A structured warning indicating non-portable behavior or provider divergence.

Fields:
- `code`: string
- `message`: string
- `scope`: operation/resource
- `provider`: provider id

### MulticloudDbError
Provider-neutral error category.

Fields:
- `category`: enum (InvalidRequest, AuthenticationFailed, AuthorizationFailed, NotFound, Conflict, Throttled, TransientFailure, PermanentFailure, ProviderError)
- `message`: string
- `provider`: provider id
- `operation`: string
- `retryable`: bool
- `provider_details`: optional object (available provider codes, request ids and native diagnostic text). Native messages/details and original causes are preserved and may contain sensitive data; applications apply logging/redaction policy. SDK document-validation and cursor callback/result-access diagnostics are separately sanitized without input values or original callback exceptions.

## Relationships
- ClientConfig selects Provider and influences capabilities.
- Client operations use ResourceAddress + Key/Document/Query.
- Query returns `OperationResponse<QueryPage>`; the page contains data and
  continuation state, while the response contains diagnostics.
- Errors are raised/returned as MulticloudDbError.

---

## Issue 25 Extensions (FR-049–FR-064)

The following entities were added or modified as part of issue 25 (Result Set Control, TTL/Write Metadata, Uniform Document Size, Provider Diagnostics).

### SortDirection (new enum)

Location: `multiclouddb-api/src/main/java/com/multiclouddb/api/SortDirection.java`

Values:
- `ASC` — ascending order
- `DESC` — descending order

### SortOrder (new class)

Location: `multiclouddb-api/src/main/java/com/multiclouddb/api/SortOrder.java`

Fields:
- `field: String` (required, non-empty — field name to sort on)
- `direction: SortDirection` (required)

Factory: `SortOrder.of(String field, SortDirection direction)`

### QueryRequest (modified)

New optional fields:
- `limit: Integer` — maximum number of items to return (Top N). `null` means no limit. Must be ≥ 1 when set.
- `orderBy: List<SortOrder>` — zero or more sort specifications. Empty list means no ordering.

Builder methods added:
- `limit(int n)` — sets Top N
- `orderBy(String field, SortDirection direction)` — appends a sort specification

Constraints:
- `limit` ≥ 1 when set (validated at construction time)
- `orderBy` is capability-gated; throws `MulticloudDbException(UNSUPPORTED_CAPABILITY)` at query time on providers that do not support ORDER BY (DynamoDB)

### DocumentMetadata (new class)

Location: `multiclouddb-api/src/main/java/com/multiclouddb/api/DocumentMetadata.java`

Fields:
- `lastModified: Instant` — last write timestamp (null if unavailable)
- `ttlExpiry: Instant` — TTL expiry timestamp (null if no TTL or provider doesn't expose it)
- `version: String` — provider-native version/ETag (null if unavailable; ETag on Cosmos)

Provider availability:
| Field | Cosmos DB | DynamoDB | Spanner |
|---|---|---|---|
| `lastModified` | ✅ via `_ts` | ❌ | ✅ (schema column) |
| `ttlExpiry` | ✅ via `_ttl`+`_ts` | ✅ via `ttlExpiry` attr | ❌ |
| `version` | ✅ ETag | ❌ | ❌ |

### DocumentResult (new class)

Location: `multiclouddb-api/src/main/java/com/multiclouddb/api/DocumentResult.java`

Fields:
- `document: Map<String, Object>` (required - detached mutable object payload)
- `metadata: DocumentMetadata` — null when `OperationOptions.includeMetadata()` is false (the default)

**API impact**: `MulticloudDbClient.read()` returns
`OperationResponse<DocumentResult>`; the response is non-null, and its result is
null with NOT_FOUND outcome on absence. `.result().document()` returns a Map.

### OperationResponse and portable diagnostics

Point writes return `OperationResponse<Void>`;
cursor discovery returns `OperationResponse<List<ChangeFeedCursor>>`.
Queries return `OperationResponse<QueryPage>` in both the public API and provider
SPI (`query` and `queryWithTranslation`). QueryPage is data-only; ChangeFeedPage
retains its own diagnostics. All diagnostic carriers expose the same immutable
OperationDiagnostics. The public wrapper finalizes start/end Instant,
monotonic Duration and SUCCESS/NOT_FOUND/FAILURE outcome; SDK errors attach that
summary while preserving their types. Ordinary validation exceptions are not
reclassified. Caller-built legacy objects can lack the new fields.

Native statusCode is paired with HTTP/GRPC statusCodeDomain. Nullable
ResourceConsumption has amount, Unit (COSMOS_REQUEST_UNIT or
DYNAMODB_CAPACITY_UNIT) and Coverage (COMPLETE, PARTIAL, UNKNOWN). It is not
currency; null is unavailable and zero is observed zero. Initial point mappings
use UNKNOWN coverage; no request/child aggregation is implied. Spanner has no
consumption value, and commit timestamps are not ETags.

OperationDiagnostics.toString() includes start/end times, duration, outcome,
status code/domain and consumption amount/unit/coverage. Unavailable fields
remain null, distinguishing absent consumption from observed zero. Existing
legacy fields and session-token masking are preserved; the text is not a stable
serialization contract.

Legacy requestCharge remains numeric with zero/unavailable ambiguity. Existing
query metadata is preserved without inferring new typed consumption from a
sentinel. Cursor summaries do not add native collectors. All public
return changes require recompilation; point/query SPI returns also migrate,
while cursor SPI methods retain their existing flow. Resource-management APIs
and SPI methods have been removed.

### OperationOptions (modified)

New optional fields:
- `ttlSeconds: Integer` — per-request TTL for write operations (`create`, `upsert`). `null` means no TTL. Must be ≥ 1 when set.
- `includeMetadata: boolean` — whether to return `DocumentMetadata` on read. Default `false`.

Builder methods added:
- `ttlSeconds(int seconds)` — sets TTL for write operations
- `includeMetadata(boolean include)` — enables metadata retrieval on reads
- `OperationOptions.builder()` — entry point for full builder pattern

Backward-compatible factory methods retained:
- `OperationOptions.defaults()` — no request overrides; without client settings, no timeout, no TTL, no metadata
- `OperationOptions.withTimeout(Duration)` — positive timeout passed to the native SDK for supported CRUD and query requests; null leaves it unset

The client's `defaultOptions` are the baseline for timeout and metadata.
Omitting request options or passing empty options inherits that baseline; an
explicit timeout or metadata flag overrides only that field on that call.
An explicit `false` disables metadata even if the client requested it.
Building a client configuration with `ttlSeconds` in `defaultOptions` throws
`IllegalArgumentException`. An item TTL must be set on each `create` or
`upsert` that needs it. `update` rejects an explicit TTL before provider I/O.
On an open client, CRUD, query, and `readChanges` reject a null options
argument with `NullPointerException` before accessing the provider. Omit
the argument to use the client defaults.

### Capability (modified — new constants)

New constants added to `Capability`:
- `ROW_LEVEL_TTL = "row_level_ttl"` — provider supports per-document expiry
- `WRITE_TIMESTAMP = "write_timestamp"` — provider exposes last-write timestamp in document metadata
- `RESULT_LIMIT = "result_limit"` — provider supports Top N result capping

### DocumentValidator (internal write validation)

Location: `multiclouddb-api/src/main/java/com/multiclouddb/api/internal/DocumentValidator.java`

Static utility:
- `MAX_NESTING_DEPTH = 32` below the root Map. Longest Map/List path wins; empty containers count.
- `validate(Map<String, Object> document, String operation)` rejects null roots,
  unsupported values, invalid keys, non-finite floating values, cycles and depth
  33 with non-retryable `INVALID_REQUEST`. Iterative traversal permits shared
  acyclic containers without modifying, copying, measuring or serializing input.

Applied in `DefaultMulticloudDbClient.create()`, `update()` and `upsert()` after
the closed-client check and before provider delegation. This replaces the existing
size validator; native storage acceptance and final partial-update size are not predicted.

### Provider Schema Changes

#### Cosmos DB
No schema change. `_ttl` and `_ts` are system-managed properties read from the response.

#### DynamoDB
`ttlExpiry` attribute (Number, epoch seconds) written when TTL is set. Attribute name defined in `DynamoConstants.ATTR_TTL_EXPIRY`.

#### Spanner
`SpannerConstants` class added centralizing all provider string literals (mirrors `CosmosConstants`/`DynamoConstants`).
