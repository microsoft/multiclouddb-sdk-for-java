# Changelog

All notable changes to the Multicloud DB SDK modules.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and all modules adhere to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## multiclouddb-api

### [Unreleased]

**Added:**

- Common `OperationResponse<T>` and diagnostics with wrapper start/end times,
  monotonic duration, outcome, native status domain, and optional resource
  consumption with explicit unit/coverage. Unavailable consumption differs
  from observed zero; legacy `requestCharge()` retains its zero sentinel.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Document application-owned, properties-based pricing policies with one
  portable estimation interface for Cosmos/Dynamo observations and explicit
  unavailable results for missing usage or external billing models. Preserve
  coverage and separate Dynamo read/write pricing. No SDK pricing API is added.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))

- Portable change-feed API in `com.multiclouddb.api.changefeed`: `ChangeFeedCursor` (opaque, persistable via `toToken(serialize)` / `fromToken(token, deserialize)` with a `now()` live-tip sentinel), `ChangeFeedPage` (events + `nextCursor` + `hasMore`/`terminal`), `ChangeEvent` (with stable `providerEventId` for dedup), `ChangeType`, and `CursorExpiredException`. Two new entry points on `MulticloudDbClient`: `listCursors(ResourceAddress)` and `readChanges(ResourceAddress, ChangeFeedCursor[, OperationOptions])`. Provider SPI methods default to `UNSUPPORTED_CAPABILITY` so existing adapters compile unchanged. The cursor wire format is opaque, version-tagged Base64URL JSON; the 24-hour portable baseline is enforced client-side on the token''s last-issued timestamp. `OperationOptions.timeout()` is not enforced on the change-feed path in this release.
- New error category `MulticloudDbErrorCategory.CURSOR_EXPIRED` carrying a canonical `providerDetails.reason` set (`TOKEN_AGED_OUT`, `PROVIDER_TRIMMED`, `ITERATOR_EXPIRED`, `MALFORMED`, `VERSION_UNSUPPORTED`, `PROVIDER_MISMATCH`, `RESOURCE_MISMATCH`), exported as public `CursorTokenCodec.REASON_*` constants.
- New error category `MulticloudDbErrorCategory.CLIENT_CLOSED` surfaced by a `DefaultMulticloudDbClient` post-close guard on every public entry point (replaces provider-specific `IllegalStateException` leaks). `MulticloudDbClient.close()` is now idempotent.
- Extended change-feed retention opt-in: `ChangeFeedConfig.extendedRetention(Duration)` (validates `> 24h`), wired into `MulticloudDbClientConfig.changeFeed(...)`, plus the new `Capability.EXTENDED_CHANGE_FEED_HISTORY`. The factory''s build-time gate refuses to instantiate a client whose provider does not declare the capability, surfacing `UNSUPPORTED_CAPABILITY(reason="extended_retention_unavailable")` before any I/O. The cursor token wire format carries an optional `"e"` field stamping the opted-in retention so a persisted cursor under a 7-day opt-in can be resumed beyond 24h up to the configured window without `TOKEN_AGED_OUT`; older tokens (no `"e"`) keep the 24h floor.
- `OperationNames.LIST_CURSORS`, `READ_CHANGES`, `PROVISION_SCHEMA` propagated through `MulticloudDbError.operation()` and `OperationDiagnostics`.

**Changed:**

- `OperationDiagnostics.toString()` now includes start/end times, outcome,
  status-code domain and consumption amount/unit/coverage. Legacy fields and
  session-token masking remain; unavailable consumption is shown as `null`.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))

- **Breaking response migration:** public point CRUD, cursor discovery and
  database/container/schema management now return `OperationResponse<T>`.
  Unwrap reads and cursor lists with `.result()`; a read miss is a non-null
  response with null result and `NOT_FOUND`. Recompile callers and external
  provider implementations. Only point SPI return types change; management/
  cursor SPI remains void/List. `QueryPage` and `ChangeFeedPage` remain unchanged
  in type and receive the shared outer summary. See
  [response migration](guide.md#response-migration).
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Query diagnostics duration now measures the public wrapper call and operation
  names identify public methods. Typed failures retain their native metadata,
  category, subtype, cause and suppressed errors. Blank/`UNKNOWN` fallback
  request IDs remain unavailable without changing raw provider error details.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Attaching query diagnostics reuses the page's already-owned list and row maps,
  avoiding a second materialization outside the measured interval. Public
  `QueryPage` constructors retain defensive copying.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))

- **Breaking numeric write contract:** create/update/upsert accept only
  Integer/Long within inclusive +/-9007199254740991 and finite Double that is
  zero or has inclusive absolute magnitude [1E-130, 9007199254740991], including
  nested values. Other classes and out-of-range writes fail before provider I/O.
  Query/read/feed/cursor rules are not narrowed. See
  [numeric migration guidance](guide.md#supported-values-and-numeric-precision).
  ([PR #131](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/131))
- Cache completed container identities during common write/cursor validation.
  Write validation rechecks subtree height at each reuse depth; cycles and writes
  beyond the 32-level boundary remain rejected. This does not bound native serialization
  of a shared graph by its distinct edges.
- Keep invalid cursor retention values out of error messages and sanitize runtime
  failures while accessing callback results. Malformed retention fields retain
  `MALFORMED`; callback contract/access failures use `IllegalStateException`
  without original messages, causes or suppressed exceptions.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Normalize unavailable change-feed images to `data() == null` rather than
  synthesizing an empty object or returning a Cosmos transport envelope.
  Alongside the JsonNode-to-Object migration, callers use `data() != null` for
  payload availability; empty Maps and null-valued fields remain distinct.
  The earlier API already allowed null data; this changes image normalization,
  not whether null is legal. Event metadata remains available.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- **Breaking:** Remove the existing 399 KiB logical JSON size gate in favor of
  native SDK/service size enforcement; identical input may succeed on one provider
  and fail on another. Common create/update/upsert validation permits 32 nested
  Map/List levels below the root Map (depth zero), with neutral-type, key,
  finite-number and cycle checks retained. Cosmos HTTP 413 retains the baseline
  non-retryable `PROVIDER_ERROR` classification.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- **Breaking:** Replace Jackson payload types with Map/Object in point-read
  and change-feed results; applications own object mapping. Cursor persistence
  now requires explicit JSON callbacks, retaining existing JSON token compatibility.
  Writes reject null roots, non-finite numbers and formerly implicitly serialized
  values outside the supported Map/List/scalar vocabulary; applications map them
  explicitly and declare their own Jackson dependencies/JPMS requirements if used.
  See the [migration guide](guide.md#migrating-from-beta2).
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))

**Documentation:**

- Clarify the supported paths and availability limits of `nativeDiagnosticsEnabled`,
  including unchanged flag-independent Cosmos slow/error logging.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Development Map examples now use the coordinated source-installed API/Cosmos/
  Dynamo `0.1.0-beta.2-SNAPSHOT` and Spanner `0.1.0-beta.1-SNAPSHOT`.
  Correct Map example symbols, payload ownership, explicit JSON callbacks and
  native-to-Map field visibility without changing runtime behavior.
- `MulticloudDbClient.delete(...)` is documented as idempotent on every provider — a missing key is a silent no-op. Callers needing to detect a missing key should use `read(...)`.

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

**Fixed:**

- Cosmos point responses now honor `nativeDiagnosticsEnabled` below the
  latency/RU thresholds. Available details are logged at INFO unless the
  existing WARN already contains them. Disabled defaults and error logging
  remain unchanged.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Invalid native RU (negative, NaN or infinite) now produces a warning and null
  consumption instead of failing successful operations or replacing original
  database errors. Other diagnostics are retained; legacy `requestCharge()` uses
  its unavailable zero sentinel. Direct `ResourceConsumption` validation is unchanged.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))

**Added:**

- Point responses preserve available HTTP status, Activity ID, RU, ETag and
  session token; absorbed read/delete 404s retain observed diagnostics.
  Exception ETag/session-token headers are matched case-insensitively and
  remain unavailable when absent.
  Consumption requires an actual charge header and uses `UNKNOWN` coverage.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Query/change-feed pages now retain available Activity/correlation ID, session
  token, response ETag and typed RU, including measured zero. Cosmos FeedResponse
  exposes no public HTTP status, so no successful page status is synthesized.
  Specialized cursor-expiry/AVAD/provisioning errors retain native diagnostics.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))

- Change-feed reader backed by `CosmosContainer.queryChangeFeed(...)` and `getFeedRanges()`. `listCursors` mints one cursor per feed range at the live tip via a one-item warmup query that captures a real continuation token (with a `@@PIT:<epoch-millis>` fallback for older SDKs). `readChanges` drains one page per call, rotates the partition list across ranges so multi-range cursors are not starved, and uses All-Versions-and-Deletes (AVAD) mode so `ChangeEvent.type()` distinguishes `CREATE` / `UPDATE` / `DELETE`. The target container must be provisioned with an AVAD `ChangeFeedPolicy`. HTTP 410 GONE on `queryChangeFeed` is mapped to `CursorExpiredException(reason=PROVIDER_TRIMMED)`.
- Extended-retention provisioning: `CosmosProviderClient.ensureContainer(address)` provisions an AVAD `ChangeFeedPolicy` carrying the duration from `ChangeFeedConfig.extendedRetention(...)` when the user opted in, and reads back the active policy — throwing `UNSUPPORTED_CAPABILITY(reason="extended_retention_not_enacted")` when a pre-existing container''s retention does not match. A 400 BadRequest whose message fingerprint indicates the Cosmos account lacks Continuous Backup is re-mapped to `UNSUPPORTED_CAPABILITY(reason="continuous_backup_required")`. `CosmosCapabilities` declares `EXTENDED_CHANGE_FEED_HISTORY_CAP` (up to 30 days via Continuous Backup; 7d minimum).
- `consistencyLevel` connection config key for opt-in client-level read consistency override (`STRONG`, `BOUNDED_STALENESS`, `SESSION`, `CONSISTENT_PREFIX`, `EVENTUAL`). When absent, reads inherit the account''s configured default.
- Typed `CLIENT_CLOSED` envelope on every post-close entry point, replacing leaked `IllegalStateException`s from azure-cosmos. `close()` is idempotent under concurrent callers.

**Changed:**

- The default provider JAR now embeds and relocates Azure SDK, Jackson, Reactor,
  Netty and their Java dependencies under `com.multiclouddb.shaded.cosmos`.
  API/SPI and SLF4J remain shared; JNA/JNA-platform remain normal external JNI
  dependencies subject to application version mediation. Coordinates and the
  explicit JPMS module name are unchanged. Updating embedded Jackson requires a
  provider release, not an application dependency override. Native cause/helper
  types and SDK extensions may require migration; see the [guide](guide.md).
- Cosmos HTTP 413 now maps to non-retryable `INVALID_REQUEST` instead of
  `PROVIDER_ERROR` wherever it reaches the common Cosmos error mapper. Native
  status, message, cause, provider/operation, provider details and existing
  diagnostics are preserved. This follow-up to the Map migration changes
  category-based application switches, metrics and custom retry policies;
  `retryable` remains false. No payload-size check or other status mapping is
  changed.
- Use detached Maps for Cosmos writes and point reads, and Object change-feed
  payloads with null meaning no available image; native Cosmos serialization remains.
  Preserve supplied empty AVAD bodies and envelope/metadata identity fallback,
  but do not expose the transport envelope as a missing image.
  The API no longer supplies/pins application Jackson, but the native Cosmos
  SDK still depends on Jackson. PR #122 itself did not add shading; the separate
  provider-isolation change above now embeds a private Jackson copy whose version
  is fixed by the provider build, not the application's dependency management.
  Common write validation now rejects null document roots before native I/O.
  **Breaking result-type migration:** see the [migration guide](guide.md#migrating-from-beta2).
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- **Breaking:** point SPI methods now return response carriers. Public
  point/cursor/management callers follow the shared
  [response migration](guide.md#response-migration); query/feed page types and
  management/cursor SPI signatures are unchanged. Recompile consumers.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Cosmos clients now always use Gateway mode with HTTP/2 enabled. The
  `azure-cosmos` dependency is upgraded from 4.78.0 to 4.82.0 so account-advertised
  Gateway V2 endpoints and the SDK connectivity probe select routing automatically.
- Managed `azure-core` 1.59.0 and `azure-json` 1.5.1 now match the Cosmos SDK
  dependency requirements instead of forcing older transitive versions.
- Gateway version selection is left to Cosmos account configuration and the
  Azure SDK. Successful construction logs the fixed Gateway/HTTP2 policy and
  automatic selection without claiming a negotiated request route. See the
  [transport design rationale](architecture.md#cosmos-gateway-transport).
- Removed the hardcoded `ConsistencyLevel.SESSION` override from `CosmosClientBuilder`. Accounts with a default of `STRONG` or `BOUNDED_STALENESS` will now serve reads at their configured level. To restore the previous behaviour, set `multiclouddb.connection.consistencyLevel=SESSION`.
- `BETWEEN` translation now wraps in parentheses (`(c.field BETWEEN @lo AND @hi)`) to avoid a Cosmos NoSQL parser ambiguity with trailing `AND`.

**Removed:**

- `connectionMode` and its public constants; Direct mode is no longer
  selectable. Stale `connectionMode`, `gatewayHttp2Enabled`, and pre-release
  `gatewayV2Enable`/`thinClientEnabled` settings fail before native builder
  construction, even for fixed-equivalent values. Multicloud DB exposes no
  HTTP-version or Gateway-version selector. See
  [migration guidance](configuration.md#removed-transport-settings).
- `CosmosConstants.CONSISTENCY_LEVEL_DEFAULT` — removed without a deprecation cycle (pre-release). Callers should use `ConsistencyLevel.SESSION` directly.

**Documentation:**

- `delete()` of a missing key is documented as a silent no-op (idempotent); the Cosmos provider continues to swallow the native 404.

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

**Fixed:**

- Invalid native capacity (negative, NaN or infinite) now produces a warning and
  null consumption instead of failing successful operations. Other diagnostics
  are retained; legacy `requestCharge()` uses its unavailable zero sentinel.
  Direct `ResourceConsumption` validation is unchanged.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))

- Decode native exponent-only `N` tokens as Double across point reads, query
  routes and selected feed images, including nested containers. Plain integer
  overflow and high-precision/number-set limitations remain.
  ([PR #131](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/131))

**Added:**

- Point responses preserve available HTTP status/request ID and consumed
  capacity, distinguishing absent capacity from observed zero. Initial coverage
  is `UNKNOWN`, not a guaranteed retry-inclusive total.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Query/Scan and both PartiQL routes populate typed consumed capacity and
  HTTP/request ID metadata; PartiQL now requests `ReturnConsumedCapacity.TOTAL`.
  Point/page/error IDs fall back to native HTTP headers when needed. Streams
  GetRecords pages (including closed shards) retain HTTP/request ID but have no
  consumed capacity. No additional requests or aggregation are introduced.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))

- Change-feed reader backed by DynamoDB Streams (`DescribeStream`, `GetShardIterator`, `GetRecords`). `listCursors` returns one cursor per open shard at the live tip with a pre-resolved `LATEST` iterator (`@@ITER:<iterator>` continuation), avoiding silent event loss between mint and first read. `readChanges` drains one shard''s page per call, rotates the partition list across shards, transitions to an `AFTER_SEQUENCE_NUMBER` continuation on the first observed record, and absorbs shard splits/closes. `TrimmedDataAccessException` → `CursorExpiredException(reason=PROVIDER_TRIMMED)`; `ExpiredIteratorException` → `reason=ITERATOR_EXPIRED`. Change-event payloads use the shared `DynamoItemMapper`; binary support and numeric exponent/overflow decoding are not added by this migration. The target table must have `StreamSpecification(NEW_AND_OLD_IMAGES)` enabled; otherwise `UNSUPPORTED_CAPABILITY(reason="stream_not_enabled")`.
- `DynamoCapabilities` declares `EXTENDED_CHANGE_FEED_HISTORY_UNSUPPORTED` (DynamoDB Streams is fixed at 24h server-side; SDK-managed archive-on-read via customer-provisioned Kafka is on the v1.x roadmap). Callers that opt in to `ChangeFeedConfig.extendedRetention(...)` fail fast at client-build time via the API-module factory gate; the `DynamoProviderClient` constructor mirrors the gate for SPI-direct integrators.
- Default sort-key ordering: scan paths sort items per-page by sort key ascending, matching DynamoDB''s native `Query` API and the Cosmos provider''s default. Per-page only.
- Typed `CLIENT_CLOSED` envelope on every post-close entry point. `close()` is idempotent and also disposes the embedded `DynamoDbStreamsClient`.

**Changed:**

- The default provider JAR now embeds and relocates AWS SDK, its JSON/HTTP stack,
  and required Java dependencies under `com.multiclouddb.shaded.dynamo`, including
  matched-version STS, SSO and SSOOIDC modules used by default credential discovery.
  API/SPI and SLF4J remain shared. Coordinates and the explicit JPMS module name
  are unchanged. Applications using AWS SDK types must declare their own SDK;
  embedded security/version updates require a provider release. Native cause/helper
  types and SDK extensions may require migration; see the [guide](guide.md).
- Map supported values directly to/from DynamoDB AttributeValue without Jackson
  trees, preserving existing numeric conversions and selected change-feed images.
  Use native image-presence flags: absent images become null, supplied empty
  images remain empty Maps, and native NULL attributes remain null-valued fields.
  Common write validation now rejects null document roots before native I/O.
  **Breaking result-type migration:** see the [migration guide](guide.md#migrating-from-beta2).
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- **Breaking:** point SPI methods now return response carriers. Public
  point/cursor/management callers follow the shared
  [response migration](guide.md#response-migration); query/feed page types and
  management/cursor SPI signatures are unchanged. Recompile consumers.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- `SORT_KEY_ASC` comparator handles numeric sort keys with type-aware comparison (Long/Integer use native compare; mixed numerics fall back to `BigDecimal`) so integers beyond `2^53` are no longer truncated.
- `BETWEEN` translation wraps in parentheses (`(field BETWEEN ? AND ?)`) for cross-provider consistency.

**Documentation:**

- `delete()` of a missing key is documented as a silent no-op (idempotent); the Dynamo provider issues an unconditional `DeleteItem`.
- AWS SDK v2 (2.34.x) bundles the DynamoDB Streams client classes inside the main `software.amazon.awssdk:dynamodb` artifact at `software.amazon.awssdk.services.dynamodb.streams.*` (verified against the published `dynamodb-2.34.0.jar`); no separate `dynamodbstreams` dependency is required. If `aws-sdk.version` is bumped, re-verify that the Streams classes remain bundled.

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

- Common response timing/outcome and available gRPC error status, without
  inventing success status, request charge or an ETag from a commit timestamp.
  Billing guidance uses Cloud Billing; no PROFILE or commit-stat collection.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- Specialized change-stream/provisioning errors retain native gRPC status/domain
  in diagnostics without changing their exception subtype, category or cause.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))

- Change-feed reader backed by Spanner change streams via the `READ_<stream>` TVF (single-use read-only transaction; 5-second bounded window per call). `listCursors` bootstraps the partition tree with a `NULL` partition token and anchors each cursor''s bookmark at `max(now, childStart)` so `now()` cursors honour their live-tip contract on the emulator. `readChanges` drains a bounded window, absorbs `child_partitions_record` rows (splits/merges), rotates the partition list, and surfaces `isTerminal()=true` when a cursor''s sole partition closes without children. Each `data_change_record.mod` becomes one `ChangeEvent` with a stable `providerEventId` (`<server_transaction_id>:<commit_ts>:<record_sequence>:<mod_index>`). `INVALID_ARGUMENT` / `NOT_FOUND` / `OUT_OF_RANGE` on the TVF → `CursorExpiredException(reason=PROVIDER_TRIMMED)`.
- Per-collection change-stream name resolution: defaults to `<collection>_changes`; override via the `changeStream.<collection>` connection key.
- Extended-retention provisioning: `SpannerProviderClient.ensureContainer(address)` emits an idempotent `CREATE CHANGE STREAM <name> FOR <table> OPTIONS (value_capture_type = ''NEW_ROW'', retention_period = ''<value>'')` when the user opted in. `value_capture_type = ''NEW_ROW''` requests new non-key column values in `mods.new_values` (the GoogleSQL default of `OLD_AND_NEW_VALUES` only carries the mutated columns). The duplicate-name path reads back the active `retention_period` from `INFORMATION_SCHEMA.CHANGE_STREAM_OPTIONS` and throws `UNSUPPORTED_CAPABILITY(reason="extended_retention_not_enacted")` on mismatch. `INVALID_ARGUMENT` from `updateDatabaseDdl(...)` mentioning `retention_period` → `UNSUPPORTED_CAPABILITY(reason="retention_exceeds_native_max")`. `SpannerCapabilities` declares `EXTENDED_CHANGE_FEED_HISTORY_CAP` (default 24h; up to 7d natively).
- Typed `CLIENT_CLOSED` envelope replacing prior raw `IllegalStateException` from `checkOpen()`. `close()` is idempotent; post-close errors attribute the failing operation instead of `"checkOpen"`.

**Changed:**

- The default provider JAR now embeds and relocates Google Cloud SDK, Gson,
  gRPC/protobuf, Guava and other Java dependencies under
  `com.multiclouddb.shaded.spanner`. API/SPI and SLF4J remain shared; Conscrypt
  remains a normal external JNI dependency subject to application mediation.
  Coordinates and the explicit JPMS module name are unchanged. Embedded library
  updates require a provider release; native cause/helper types and SDK extensions
  may require migration. Stored JSON/metadata/change-stream semantics are unchanged.
  See the [guide](guide.md).
- Map values to Spanner typed mutations and detached row Maps, preserving
  existing storage formats and numeric conversions. Keep JSON processing
  internal to the provider and correct numeric lexical-length accounting.
  Normalize missing/null change-feed images to null and respect capture mode:
  NEW_VALUES/NEW_ROW deletes have no payload; collected empty images and
  null-valued fields remain preserved.
  Payload availability does not guarantee a complete captured document image.
  PR #122 added direct `com.google.code.gson:gson:2.15.0` and source-level JPMS
  `requires com.google.gson`. The separate isolation change above embeds relocated
  Gson; the published POM and final module descriptor no longer require external Gson.
  Common write validation now rejects null document roots before native I/O.
  **Breaking result-type migration:** see the [migration guide](guide.md#migrating-from-beta2).
  **Compatibility:** strict JSON parsing rejects unpaired UTF-16 surrogates;
  legacy marked rows may return raw text. Malformed field metadata disables
  filtering/stamping and can expose previously excluded columns. Review
  [existing-data guidance](guide.md#spanner-json-unicode-compatibility) before upgrading.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- `upsert(address, key, document)` uses Spanner `INSERT_OR_UPDATE` (was `REPLACE`). `REPLACE` is internally delete-then-insert, which change streams surface as `mod_type=INSERT` — making a second upsert of the same key appear as `ChangeType.CREATE` instead of `ChangeType.UPDATE`. `INSERT_OR_UPDATE` matches Cosmos AVAD and DynamoDB Streams.
- Spanner instance creation in `ensureDatabase` is gated to emulator mode. In production the instance is expected to pre-exist; only the database is created.
- Supported complex container values (`Map`, `List`) round-trip through STRING columns using an unambiguous prefix marker (`U+0001` + `mcdb:json:`).
- `BETWEEN` translation wraps in parentheses (`(field BETWEEN @lo AND @hi)`) for cross-provider consistency.

**Breaking changes:**

- Point SPI methods now return response carriers. Public point/cursor/management
  callers follow the shared [response migration](guide.md#response-migration);
  query/feed page types and management/cursor SPI signatures are unchanged.
  Recompile consumers.
  ([PR #133](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/133))
- `update()` is a partial update preserving previously written fields (read-modify-write transaction). **Known cross-provider asymmetry:** Cosmos and DynamoDB `update()` are still full-document replaces.
- Document field named `data` is rejected with `MulticloudDbException(INVALID_REQUEST)` (case-insensitive — Spanner resolves column names case-insensitively). The `data` column is reserved for the internal `FIELD_DATA` metadata.
- `upsert()` is a full document replace; columns absent from the upserted document become NULL on read (matches the Cosmos / DynamoDB upsert contract).
- Customer-managed tables require a `data STRING(MAX)` column. Tables created by `ensureContainer()` already include it; tables provisioned outside the SDK must run `ALTER TABLE <table> ADD COLUMN data STRING(MAX);`.
- `ensureDatabase(name)` throws `MulticloudDbException(INVALID_REQUEST)` when `name` does not match the configured `databaseId`.
- Lifecycle errors are typed: `checkOpen()` throws `MulticloudDbException(CLIENT_CLOSED)`, `ensureDatabase` name-mismatch throws `MulticloudDbException(INVALID_REQUEST)`, replacing the prior raw `IllegalStateException` / `IllegalArgumentException`.
- `SpannerRowMapper.toMap()` preserves explicitly written `null` values; callers iterating `page.items().get(i)` must tolerate `null`.

**Fixed:**

- Treat top-level JSON `null` FIELD_DATA as malformed metadata on partial update:
  preserve old columns without stamping a replacement list. `[]` remains valid.
- Retain native JSON representations for Spanner change-feed values, including
  numeric strings. Metadata-driven INT64 normalization remains deferred.
  ([PR #122](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/122))
- Default `ORDER BY` no longer fires for aggregate / `GROUP BY` queries (GoogleSQL rejects with `column not aggregated`). It also no longer duplicates primary-key columns when the caller already sorts by them, and `ORDER BY` detection ignores string literals (so `WHERE comment = ''please ORDER BY date''` is no longer a false positive).
- Legacy / pre-`FIELD_DATA` rows preserve every column on read and `update()`. When `FIELD_DATA` is absent or malformed, the reader applies the historical "no metadata => no filtering" rule; `update()` deliberately leaves `FIELD_DATA` alone so the reader''s fallback continues to project all legacy columns. A subsequent `upsert()` or `create()` promotes the row into the metadata regime.
- `ensureDatabase()` / `ensureContainer()` no longer leak raw `RuntimeException` on non-Spanner failures. `InterruptedException` → `TRANSIENT_FAILURE`; non-Spanner causes inside the admin `ExecutionException` → `PROVIDER_ERROR`.
- Applications must explicitly convert unsupported Java values (for example, `java.time.Instant`) to supported Map/List/scalar values; common validation rejects them rather than invoking `toString()`.

**Known limitations:**

- `setMutationValue` / `bindParameter` write `(String) null` for null values regardless of the target column type. Writing `null` into a Spanner `INT64`, `BOOL`, or `FLOAT64` column will be rejected. Workaround: pass a typed zero / sentinel value, or wrap the column in a STRING.

**Documentation:**

- `delete()` of a missing key is documented as a silent no-op (idempotent); `Mutation.delete(table, Key.of(pk, sk))` is idempotent natively.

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
