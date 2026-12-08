# Changelog — multiclouddb-provider-spanner

All notable changes to the `multiclouddb-provider-spanner` module will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this module adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Removed

- **Breaking:** Remove resource provisioning APIs, provisioning-only constants, instance/database/table DDL,
  change-stream DDL, and provisioning-time retention drift checks/error mappings.
  Provision schemas and feed settings outside the SDK.
  This supersedes earlier provisioning entries below; Change Feed capability
  gates remain disabled. See [migration](../docs/guide.md#provisioning-resources-outside-the-sdk).

### Added

- Operation diagnostics with timing, outcome and available gRPC error status.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Change-stream reader with live-tip cursors, split/merge handling, stable event
  IDs and terminal detection. Expired history reports `PROVIDER_TRIMMED`.
  Reads use bounded 5-second windows; a stream must exist for the target table.
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Per-collection stream names default to `<collection>_changes`; override with
  `changeStream.<collection>`.
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Opt-in change-stream retention up to 7 days, provisioned with `NEW_ROW` capture.
  Existing retention mismatches report `extended_retention_not_enacted`;
  unsupported durations report `retention_exceeds_native_max`.
  See [retention guidance](../docs/guide.md#extending-change-feed-history-beyond-24-hours).
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Idempotent `close()` and operation-attributed `CLIENT_CLOSED` errors after closing.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))

### Changed

- Temporarily disable Change Feed via capability gates; retain APIs and implementation.
  ([PR #144](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/144); [re-enablement issue](https://github.com/microsoft/multiclouddb-sdk-for-java/issues/145))
- **Breaking:** Portable `update()` now fails with `UNSUPPORTED_CAPABILITY` on Spanner.
  See [update migration](../docs/guide.md#update-migration).
  ([PR #136](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/136))
- **Breaking:** Point SPI return types change; see
  [response migration](../docs/guide.md#response-migration).
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- **Breaking:** Embed relocated Google Cloud SDK/Java dependencies, including Gson,
  in the default JAR; native cause class identities change. API/SLF4J and Conscrypt
  remain external; coordinates and JPMS module name are unchanged. Embedded updates
  require a provider release. See [migration guidance](../docs/guide.md#migrating-from-beta2).
  ([PR #130](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/130))
- **Breaking:** Make `SpannerRowMapper` package-private; use the portable client API.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Normalize missing feed images and `NEW_VALUES`/`NEW_ROW` delete payloads to null.
  Preserve collected empty images, null-valued fields and metadata; payloads are
  not guaranteed to be complete document images.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- **Breaking:** Use typed mutations and detached Map results with internal Gson
  processing; reject null write roots. Storage formats and numeric conversions
  remain unchanged. See [Map migration](../docs/guide.md#migrating-from-beta2).
  Strict JSON parsing rejects unpaired UTF-16 surrogates; legacy rows may return
  raw text, and malformed metadata may expose previously excluded columns.
  Review [existing-data guidance](../docs/guide.md#spanner-json-unicode-compatibility).
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Use `INSERT_OR_UPDATE` so repeated upserts emit UPDATE change events, while
  retaining full-document replacement on portable reads.
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Create instances only in emulator mode; production instances must pre-exist.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- Round-trip Map/List values through marked STRING columns without misreading
  JSON-looking user strings; leading marker characters are escaped.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- **Breaking:** Legacy Spanner SPI updates preserve previously written fields.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- **Breaking:** Reject document field `data` case-insensitively with `INVALID_REQUEST`;
  rename it to avoid the reserved metadata column.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- **Breaking:** `upsert()` replaces the SDK-visible document; omitted fields are
  no longer returned by `read()`.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- **Breaking:** Customer-managed tables require `data STRING(MAX)`; run
  `ALTER TABLE <table> ADD COLUMN data STRING(MAX);` if absent.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- **Breaking:** `ensureDatabase(name)` rejects names other than configured
  `databaseId` with `INVALID_REQUEST`; use a new client for another database.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- **Breaking:** Catch `MulticloudDbException` for lifecycle/name errors and branch
  on `CLIENT_CLOSED` / `INVALID_REQUEST`, not raw JDK exception types.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- **Breaking:** Preserve explicitly written nulls in row Maps; make callers null-safe.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- Parenthesize `BETWEEN` predicates for cross-provider consistency.
  ([PR #70](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/70))

### Fixed

- When `FIELD_DATA` is missing/malformed (including JSON null), reads return all
  columns and legacy SPI updates leave the field list untouched; `[]` remains valid.
  Create/upsert writes a complete metadata stamp.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Retain native JSON feed values, including numeric strings; INT64 normalization remains deferred.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Reject unsupported Java values instead of invoking `toString()`; explicitly map
  them to supported Map/List/scalar values.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Suppress default ordering for aggregate/GROUP BY queries, avoid duplicate key
  tiebreakers and ignore `ORDER BY` inside string literals.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- Normalize provisioning failures: interruptions become retryable `TRANSIENT_FAILURE`
  with interrupt status restored; other non-Spanner causes become `PROVIDER_ERROR`.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))

### Documentation

- Clarify that deleting a missing key is an idempotent no-op.
  ([PR #70](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/70))

### Known limitations

- Top-level nulls are bound as STRING nulls, so non-STRING columns can reject them.
  Use a schema-compatible sentinel or STRING column; typed-null binding remains unsupported.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))

## [0.1.0-beta.1] — 2026-04-23

### Added

- The Spanner client now contributes the canonical
  `multiclouddb-sdk-java/<version>` token to the outgoing gRPC `user-agent`
  metadata via gax `FixedHeaderProvider`. The gax channel preserves the
  underlying gRPC default user-agent and merges this token alongside it. When
  `MulticloudDbClientConfig.Builder.userAgentSuffix(String)` is configured,
  the suffix is appended to the token.

#### Provider adapter and client

- `SpannerProviderAdapter` — SPI entry point auto-discovered via
  `ServiceLoader`; registers as `ProviderId.SPANNER` and supplies
  `SpannerProviderClient` and `SpannerExpressionTranslator`
- `SpannerProviderClient` — full `MulticloudDbProviderClient` implementation
  backed by the Google Cloud Spanner Java client library

#### Authentication

- **Application Default Credentials** — uses the Google Cloud ADC chain
  (service account JSON, `gcloud auth`, Compute Engine metadata, etc.) for
  production environments
- **Emulator support** — when `connection.emulatorHost` is set, routes traffic
  to the Spanner emulator and bypasses normal cloud authentication

#### Connection configuration

- Required: `connection.instanceId`, `connection.databaseId`
- Optional: `connection.projectId` (defaults to `"test-project"`),
  `connection.emulatorHost`

#### CRUD operations

- `create` — Spanner `INSERT` mutation with `partitionKey` and `sortKey`
  columns; sort key defaults to partition key when absent; additional document
  fields written as individual columns via `writeMutationFields`
- `read` — GoogleSQL `SELECT * FROM <table> WHERE partitionKey = @partitionKey
  AND sortKey = @sortKey` via `singleUse().executeQuery()`; returns `null` when
  no row matches
- `update` — Spanner `UPDATE` mutation (fails if row does not exist)
- `upsert` — Spanner `INSERT_OR_UPDATE` mutation (merging upsert; superseded
  by `REPLACE` semantics in the Unreleased section — see *Breaking changes*
  above)
- `delete` — Spanner `DELETE` mutation using `KeySet.singleKey()`; `NOT_FOUND`
  is silently ignored for idempotent delete semantics

#### Query support

- **Native GoogleSQL passthrough** — execute raw GoogleSQL via
  `QueryRequest.nativeExpression()`
- **Full table scan** — when no expression is provided or expression equals
  the Cosmos-style sentinel `SELECT * FROM c`
- **Portable expression translation** — automatic translation via
  `SpannerExpressionTranslator` in the `queryWithTranslation` path
- **Partition-key scoping** — automatically appends
  `partitionKey = @_pkval` when `QueryRequest.partitionKey()` is set
- Named parameter binding supporting String, Long, Double, Boolean, and
  `byte[]` types; parameter names have leading `@` stripped for Spanner
  binding compatibility

#### Expression translation (`SpannerExpressionTranslator`)

- Translates the portable AST to GoogleSQL
  `SELECT * FROM <container> WHERE ...` syntax with named `@parameter`
  placeholders
- Comparison, logical, NOT, IN, BETWEEN expressions fully supported
- Portable function mapping:
  - `starts_with` → `STARTS_WITH(...)`
  - `contains` → `STRPOS(...) > 0`
  - `field_exists` → `field IS NOT NULL`
  - `string_length` → `CHAR_LENGTH(...)`
  - `collection_size` → `ARRAY_LENGTH(...)`

#### Row mapping (`SpannerRowMapper`)

- Read-side conversion from Spanner `ResultSet` rows to portable
  `Map<String, Object>` and Jackson `JsonNode`
- Type mapping: `STRING` → string, `INT64` → long, `FLOAT64` → double,
  `BOOL` → boolean, `BYTES` → Base64 string, `TIMESTAMP`/`DATE` → ISO string,
  `JSON` → parsed JSON node (with raw-string fallback)
- Null values mapped to JSON null / Java null

#### Error mapping (`SpannerErrorMapper`)

- Maps Spanner gRPC `ErrorCode` to portable error categories:
  - `INVALID_ARGUMENT` → `INVALID_REQUEST`
  - `NOT_FOUND` → `NOT_FOUND`
  - `ALREADY_EXISTS`, `ABORTED` → `CONFLICT`
  - `PERMISSION_DENIED` → `AUTHORIZATION_FAILED`
  - `UNAUTHENTICATED` → `AUTHENTICATION_FAILED`
  - `RESOURCE_EXHAUSTED` → `THROTTLED`
  - `FAILED_PRECONDITION` → `INVALID_REQUEST`
  - `UNIMPLEMENTED` → `UNSUPPORTED_CAPABILITY`
  - `UNAVAILABLE` → `TRANSIENT_FAILURE`
- Retryable flag sourced from `SpannerException.isRetryable()`
- Captures gRPC status name and error message in provider details
- Non-Spanner exceptions mapped to `PROVIDER_ERROR` with retryable `false`

#### Pagination (`SpannerContinuationToken`)

- Offset-based pagination encoded as opaque Base64-URL tokens (no padding)
- Provider client applies `LIMIT pageSize + 1 OFFSET offset` to detect whether
  more pages exist
- Decode gracefully returns offset `0` for null, blank, or malformed tokens

#### Provisioning

- `ensureDatabase` — no-op (database is selected at construction time)
- `ensureContainer` — probes table existence with `SELECT 1 FROM <table>
  LIMIT 1`; if missing, creates DDL with fixed schema: `partitionKey
  STRING(MAX) NOT NULL`, `sortKey STRING(MAX) NOT NULL`, `data STRING(MAX)`,
  `PRIMARY KEY (partitionKey, sortKey)` via `DatabaseAdminClient.
  updateDatabaseDdl()`; ignores `"Duplicate name in schema"` race conditions

#### Capabilities

- Reports all 13 well-known capabilities as supported with Spanner-specific
  notes: continuation-token paging (offset-based), cross-partition query,
  transactions, batch operations, strong consistency (external consistency),
  native SQL query (GoogleSQL), change feed, portable expression translation,
  LIKE operator, ORDER BY, ENDS_WITH, REGEX_MATCH, and case functions

#### Dependencies

- Google Cloud Spanner (`google-cloud-spanner 6.62.0`)
