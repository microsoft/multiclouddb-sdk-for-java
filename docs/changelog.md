# Changelog

All notable changes to the Multicloud DB SDK modules.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and all modules adhere to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## Unreleased resource-management removal (all providers)

- **Breaking:** Remove `ensureDatabase`, `ensureContainer`, and `provisionSchema`
  from the client, SPI, and built-in providers, and remove their operation-name
  constants. Callers and custom providers must recompile.
- Resources, schemas, feed capture modes, and retention are now exclusively
  operator-managed. No SDK resource creation, DDL, readiness waits, or
  provisioning-time drift checks remain. Change Feed gates stay disabled.
- See [migration and external provisioning examples](guide.md#provisioning-resources-outside-the-sdk).
  Earlier provisioning entries below describe superseded or historical behavior.

## multiclouddb-api

### [Unreleased]

**Added:**

- Operation diagnostics with timing, outcomes and available provider metadata/consumption.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Portable change-feed cursors, pages and events with stable IDs, typed
  `CURSOR_EXPIRED` reasons and operation names. `listCursors`/`readChanges` use a
  24-hour baseline; `OperationOptions.timeout()` is not enforced for feed reads.
  See the [change-feed guide](guide.md#when-to-use-change-feeds).
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Opt-in retention beyond 24 hours with capability gating and persisted cursor
  retention; unsupported providers fail before I/O.
  See [retention guidance](guide.md#extending-change-feed-history-beyond-24-hours).
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Typed `CLIENT_CLOSED` errors after closing and idempotent `close()`.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))

**Changed:**

- Temporarily disable Change Feed across built-in providers via capability gates; APIs remain available.
  ([PR #144](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/144); [re-enablement issue](https://github.com/microsoft/multiclouddb-sdk-for-java/issues/145))
- **Breaking:** `update()` now changes only the supplied fields on Cosmos DB and DynamoDB; Spanner is unsupported.
  See [update migration](guide.md#update-migration).
  ([PR #136](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/136))
- **Breaking:** Point, cursor-discovery and management calls now return
  `OperationResponse<T>`. Missing reads return a null result with `NOT_FOUND`.
  See [response migration](guide.md#response-migration).
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Include timing, outcome and consumption details in `OperationDiagnostics.toString()`,
  retaining session-token masking.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- **Breaking:** Create/update/upsert numeric values, including nested values, must
  be Integer/Long within +/-9007199254740991 or finite Double that is zero or has
  absolute magnitude [1E-130, 9007199254740991] (inclusive).
  Other numeric values fail before I/O; read/query/feed/cursor policies
  are unchanged. Explicitly map unsupported values; see
  [numeric migration guidance](guide.md#supported-values-and-numeric-precision).
  ([PR #131](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/131))
- **Breaking:** Cursor deserializer callbacks reject BigInteger/BigDecimal
  subclasses with `IllegalStateException`; return standard numeric classes.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Avoid repeated validation of shared Map/List subgraphs, retaining cycle and
  write-depth checks; native serialization expansion remains unbounded.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Sanitize cursor retention/callback failures without exposing callback messages
  or causes; retain `MALFORMED` and `IllegalStateException` classifications.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Normalize unavailable feed images to `data() == null`, retaining event metadata.
  Check `data() != null`; supplied empty Maps remain valid images.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- **Breaking:** Replace the 399 KiB logical-size gate with provider-native limits
  and cap write nesting at 32 Map/List levels below the root. Size acceptance
  can differ by provider; see [size guidance](guide.md#document-size-enforcement).
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- **Breaking:** Replace Jackson result payloads with Map/Object and require explicit
  JSON callbacks for cursor persistence (existing tokens remain compatible).
  Applications own mapping and JSON dependencies; writes reject null roots,
  non-finite numbers and unsupported Java values instead of serializing them.
  See [migration guidance](guide.md#migrating-from-beta2).
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))

**Documentation:**

- Align Map examples with source-installed versions, application-owned mapping,
  cursor callbacks and result ownership.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Clarify that deleting a missing key is an idempotent no-op; use `read()` to detect absence.
  ([PR #70](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/70))

### [0.1.0-beta.1] - 2026-04-23

**Added:**

- `MulticloudDbClientConfig.Builder.userAgentSuffix(String)` - optional
  caller-supplied token appended to the SDK user-agent header sent by all
  provider clients.
- `MulticloudDbClientConfig.userAgentSuffix()` - accessor returning the
  configured suffix, or `null` if unset.
- `com.multiclouddb.spi.SdkUserAgent` - SPI helper that builds the canonical
  `multiclouddb-sdk-java/<version>` user-agent token.
- `MulticloudDbClient` - synchronous, provider-agnostic interface for CRUD,
  query, and schema provisioning
- `MulticloudDbClientFactory` - discovers provider adapters via `ServiceLoader`
- `MulticloudDbClientConfig` - immutable builder-pattern configuration
- `QueryRequest` - portable expression or native expression passthrough with
  named parameters, pagination, partition key scoping, limit, and orderBy
- `MulticloudDbKey` - portable `(partitionKey, sortKey)` identity
- `ResourceAddress` - `(database, collection)` targeting
- Portable expression parser, validator, and translator SPI
- `CapabilitySet` - runtime capability introspection
- `MulticloudDbException` - structured error model with portable categories
- `OperationDiagnostics` - latency, request charge, request ID
- `DocumentMetadata` - last modified, TTL expiry, version/ETag
- Document size enforcement (399 KB limit)

**Validation:**

- `userAgentSuffix(String)` rejects values longer than 256 characters and
  non-printable US-ASCII, protecting against header injection.

---

## multiclouddb-provider-cosmos

### [Unreleased]

**Added:**

- Operation diagnostics with available RU and native metadata.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- AVAD change-feed reader with live-tip cursors, fair range traversal and typed
  create/update/delete events. Requires an AVAD policy; HTTP 410 reports `PROVIDER_TRIMMED`.
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Opt-in AVAD retention (7-30 days with Continuous Backup), with policy read-back
  and typed errors for retention mismatches or missing Continuous Backup.
  See [retention guidance](guide.md#extending-change-feed-history-beyond-24-hours).
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Typed `CLIENT_CLOSED` errors and concurrency-safe, idempotent `close()`.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- Optional `consistencyLevel` override; otherwise inherit account consistency.
  ([PR #66](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/66))

**Changed:**

- **Breaking:** `update()` now patches an existing document instead of replacing it.
  See [update migration](guide.md#update-migration).
  ([PR #136](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/136))
- **Breaking:** Point SPI return types change; see
  [response migration](guide.md#response-migration).
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- **Breaking:** Embed relocated Azure SDK/Java dependencies in the default JAR;
  native cause class identities change. API/SLF4J and JNA/JNA-platform remain
  external; coordinates and JPMS module name are unchanged. Embedded updates
  require a provider release. See [migration guidance](guide.md#migrating-from-beta2).
  ([PR #130](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/130))
- Map HTTP 413 to non-retryable `INVALID_REQUEST` instead of `PROVIDER_ERROR`;
  update category-based error handling. Native details and diagnostics are retained.
  ([PR #132](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/132))
- **Breaking:** Use detached Map/Object payloads with native Cosmos serialization.
  Missing feed images become null; empty images remain distinct. Applications own
  mapping and Jackson dependencies; see [Map migration](guide.md#migrating-from-beta2).
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Always use Gateway/HTTP2 with automatic Gateway version selection. Upgrade
  `azure-cosmos` to 4.82.0 and align `azure-core` 1.59.0 / `azure-json` 1.5.1;
  construction logs policy, not negotiated routing.
  ([PR #101](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/101))
- Parenthesize `BETWEEN` to avoid parser ambiguity with trailing `AND`.
  ([PR #70](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/70))
- Inherit account consistency instead of forcing SESSION; set
  `multiclouddb.connection.consistencyLevel=SESSION` to restore prior behavior.
  ([PR #66](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/66))

**Fixed:**

- Honor `nativeDiagnosticsEnabled` for fast point operations.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Treat invalid native RU as unavailable without masking operation results or errors.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))

**Removed:**

- Direct-mode selection and transport selectors (`connectionMode` and its public
  constants, `gatewayHttp2Enabled`, `gatewayV2Enable`, `thinClientEnabled`).
  Stale settings fail fast; see [migration guidance](configuration.md#removed-transport-settings).
  ([PR #101](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/101))
- `CosmosConstants.CONSISTENCY_LEVEL_DEFAULT`; use `ConsistencyLevel.SESSION` directly.
  ([PR #66](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/66))

**Documentation:**

- Clarify that deleting a missing key is an idempotent no-op.
  ([PR #70](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/70))

### [0.1.0-beta.1] - 2026-04-23

**Added:**

- User-Agent header stamping with `multiclouddb-sdk-java/<version>` token
  and optional user-configured suffix.
- `CosmosProviderAdapter` - SPI entry point for Cosmos DB
- `CosmosProviderClient` - full implementation backed by Azure Cosmos DB Java SDK v4
- Master-key and Azure Identity (Entra ID) authentication
- Gateway and Direct connection modes
- Full CRUD with automatic field injection (`id`, `partitionKey`)
- Portable expression translation to Cosmos SQL
- Native SQL passthrough
- Cross-partition query support (capability-gated)
- Schema provisioning (database + container creation)

---

## multiclouddb-provider-dynamo

### [Unreleased]

**Added:**

- Operation diagnostics with available consumed capacity and native metadata.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Streams reader with live-tip cursors, fair shard traversal and split handling.
  Requires `NEW_AND_OLD_IMAGES`; reports `stream_not_enabled`, `PROVIDER_TRIMMED`
  or `ITERATOR_EXPIRED` as appropriate.
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Explicitly reject extended retention: DynamoDB Streams retains only 24 hours.
  Client construction fails with `UNSUPPORTED_CAPABILITY` when opted in.
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Typed `CLIENT_CLOSED` errors and idempotent `close()`, including the Streams client.
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Sort scan results by sort key ascending within each page, not across pages.
  ([PR #54](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/54))

**Changed:**

- **Breaking:** `update()` now changes only the supplied attributes instead of replacing the item.
  See [update migration](guide.md#update-migration).
  ([PR #136](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/136))
- **Breaking:** Point SPI return types change; see
  [response migration](guide.md#response-migration).
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- **Breaking:** Embed relocated AWS SDK/Java dependencies, including STS/SSO/SSOOIDC
  for credential discovery, in the default JAR. Native cause class identities change;
  API/SLF4J remain external. Applications using AWS types need their own SDK;
  embedded updates require a provider release. Coordinates and JPMS module name
  are unchanged; see [migration guidance](guide.md#migrating-from-beta2).
  ([PR #130](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/130))
- **Breaking:** Use direct Map/AttributeValue conversion and make `DynamoItemMapper`
  package-private. Missing feed images become null; empty images and null-valued
  fields are preserved. Null write roots are rejected; use the portable client API.
  See [Map migration](guide.md#migrating-from-beta2).
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Parenthesize `BETWEEN` for cross-provider consistency.
  ([PR #70](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/70))
- Compare numeric sort keys without truncating integers beyond `2^53`.
  ([PR #54](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/54))

**Fixed:**

- Treat invalid native capacity as unavailable without failing successful operations.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Decode exponent-only numbers as Double in reads, queries and feed images,
  including nested values; precision/overflow limitations remain.
  ([PR #131](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/131))

**Documentation:**

- Clarify that AWS SDK v2 bundles Streams in `dynamodb`; no separate dependency is needed.
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Clarify that deleting a missing key is an idempotent no-op.
  ([PR #70](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/70))

### [0.1.0-beta.1] - 2026-04-23

**Added:**

- User-Agent suffix support via `SdkAdvancedClientOption.USER_AGENT_SUFFIX`.
- `DynamoProviderAdapter` - SPI entry point for DynamoDB
- `DynamoProviderClient` - full implementation backed by AWS SDK for Java 2.25.16
- AWS credential authentication (access key + secret key)
- Full CRUD with `attribute_not_exists` / `attribute_exists` guards
- Portable expression translation to PartiQL
- Native PartiQL passthrough
- Schema provisioning (table creation with ACTIVE-wait)

---

## multiclouddb-provider-spanner

### [Unreleased]

**Added:**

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
  Retention mismatches report `extended_retention_not_enacted`; unsupported
  durations report `retention_exceeds_native_max`.
  See [retention guidance](guide.md#extending-change-feed-history-beyond-24-hours).
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Idempotent `close()` and operation-attributed `CLIENT_CLOSED` errors after closing.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))

**Changed:**

- **Breaking:** Portable `update()` now fails with `UNSUPPORTED_CAPABILITY` on Spanner.
  See [update migration](guide.md#update-migration).
  ([PR #136](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/136))
- **Breaking:** Point SPI return types change; see [response migration](guide.md#response-migration).
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- **Breaking:** Embed relocated Google Cloud SDK/Java dependencies, including Gson,
  in the default JAR; native cause class identities change. API/SLF4J and Conscrypt
  remain external; coordinates and JPMS module name are unchanged. Embedded updates
  require a provider release. See [migration guidance](guide.md#migrating-from-beta2).
  ([PR #130](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/130))
- **Breaking:** Use typed mutations and detached Map results with internal Gson;
  make `SpannerRowMapper` package-private and reject null write roots.
  Missing feed images and `NEW_VALUES`/`NEW_ROW` delete payloads become null;
  empty images and null-valued fields remain distinct. Images may be incomplete.
  Strict JSON parsing rejects unpaired UTF-16 surrogates; legacy rows may return
  raw text and malformed metadata may expose previously excluded columns.
  See [Map migration](guide.md#migrating-from-beta2) and
  [existing-data guidance](guide.md#spanner-json-unicode-compatibility).
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Use `INSERT_OR_UPDATE` so repeated upserts emit UPDATE change events, while
  retaining full-document replacement on portable reads.
  ([PR #84](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/84))
- Create instances only in emulator mode; production instances must pre-exist.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))
- Round-trip Map/List values through marked STRING columns without misreading
  JSON-looking user strings.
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
- Parenthesize `BETWEEN` for cross-provider consistency.
  ([PR #70](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/70))

**Fixed:**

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

**Documentation:**

- Clarify that deleting a missing key is an idempotent no-op.
  ([PR #70](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/70))

**Known limitations:**

- Top-level nulls are bound as STRING nulls, so non-STRING columns can reject them.
  Use a schema-compatible sentinel or STRING column; typed-null binding remains unsupported.
  ([PR #78](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/78))

### [0.1.0-beta.1] - 2026-04-23

**Added:**

- User-Agent support via gax `FixedHeaderProvider`.
- `SpannerProviderAdapter` - SPI entry point for Spanner
- `SpannerProviderClient` - full implementation backed by Google Cloud Spanner 6.62.0
- GCP credential and emulator authentication
- Full CRUD with mutation-based writes
- Portable expression translation to GoogleSQL
- Native GoogleSQL passthrough
- Schema provisioning (DDL-based table creation)
