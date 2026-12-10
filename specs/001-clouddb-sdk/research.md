# Research: Multicloud DB SDK

This document resolves key design choices for the Multicloud DB SDK and records rationale + alternatives.

## Decision 1: Implementation language and packaging
- Decision: Implement the initial SDK in **Java** (targeting Java 17 LTS) and publish as Maven artifacts.
- Rationale: This repository is the Java SDK implementation; the three official provider SDKs are mature on Java, and a Java-first portable contract is the fastest path to a credible conformance suite.
- Alternatives considered:
  - Start in a different language first: would delay Java adoption and duplicate contract/testing work.
  - Multi-language from day one: too much surface area and build/release complexity for the MVP.

## Decision 2: Provider SDKs to wrap (Java)
- Decision:
  - Cosmos DB: `com.azure:azure-cosmos` (Cosmos DB Java SDK v4)
  - DynamoDB: `software.amazon.awssdk:dynamodb` (AWS SDK for Java v2)
  - Spanner: `com.google.cloud:google-cloud-spanner`
- Rationale: Officially supported, widely used SDKs with stable auth/transport and operational semantics. Adapters should delegate I/O + auth to these SDKs.
- Alternatives considered:
  - Non-official community clients: higher operational risk and weaker long-term support.

## Decision 3: API style (sync vs async)
- **Decision:** Sync-first portable contract. No portable async surface in the current version.
- **Rationale:** The three provider SDKs use fundamentally incompatible async models:
  | Provider | Async model | Type |
  |---|---|---|
  | Cosmos DB | Reactor (`Mono`/`Flux`) | `CosmosAsyncClient` |
  | DynamoDB | `CompletableFuture` | `DynamoDbAsyncClient` |
  | Spanner | Guava `ApiFuture` / gRPC | `Spanner` |

  A portable async surface would either:
  1. Force a heavy reactive dependency (Reactor) onto all callers regardless of provider, or
  2. Reduce to `CompletableFuture` as the LCD, requiring Cosmos to block-then-wrap from Reactor, and adding thread-pool management to every adapter.

  Neither is acceptable at this stage. The sync contract is sufficient for all currently demonstrated use cases and the conformance test suite.

- **How async is handled today:** `nativeClient(Class<T>)` gives direct access to the provider's own async client — `CosmosAsyncClient`, `DynamoDbAsyncClient`, `Spanner` — without any wrapping overhead. This breaks portability by definition but gives full fidelity to the provider's native async model.

- **When to revisit:** Add a portable async surface when:
  1. A concrete customer use case cannot be satisfied by the sync API + `nativeClient()` escape hatch, **and**
  2. The sync API design is stable enough that async methods can mirror it 1:1 without rework.
  The natural choice at that point is `CompletableFuture<T>` (standard Java, no extra deps) with each adapter wrapping its own model.

- **Alternatives considered:**
  - Async-first: complicates cancellation semantics and forces a lowest-common-denominator model onto all callers from day one.
  - Dual sync+async from day one: doubles the public surface and test burden while the sync contract is still evolving.

## Decision 4: Portable data representation
- Decision: Portable document payload is JSON-like: objects, arrays, strings, numbers, booleans, null.
- Rationale: Maps well to Cosmos documents, DynamoDB items (with conversion), and Spanner rows (with mapping).
- Alternatives considered:
  - Strongly typed models: harder to keep language-neutral across future FFI.
  - Provider-native encodings only: harms portability.

## Decision 5: Key model
- Decision: Represent keys as an explicit structured object that can express:
  - `id` (logical identifier)
  - optional `partition` component(s)
  - optional `composite` components
- Rationale: Supports partitioned keys (Cosmos), partition+sort keys (Dynamo), and primary key columns (Spanner) without forcing provider conditionals in application code.
- Alternatives considered:
  - Single string key: insufficient for Dynamo/Spanner.
  - Separate APIs per provider: violates portability-first default.

## Decision 6: Query contract and paging
- Decision: Provide a portable `query()` with:
  - a query expression (portable form and/or provider-native string)
  - parameters
  - page size
  - continuation token
- Rationale: Users need cross-provider query + paging; continuation tokens are the only scalable portable paging mechanism.
- Alternatives considered:
  - Offset-based paging: non-portable and often inefficient.

## Decision 7: Capabilities — discoverable, not assumed
- **Decision:** Capabilities are first-class and discoverable at runtime via `client.capabilities()`. The API exposes only the portable common denominator by default. Provider-specific opt-ins and non-portable features are not exposed until there is demonstrated customer need.
- **Rationale:** Prevents "it worked on Cosmos" surprises. Discoverable capabilities let callers make informed decisions (check before use, not fail at runtime). Exposing only the common denominator keeps the contract credible and testable.
- **Alternatives considered:**
  - Best-effort behavior with docs only: too easy to miss and too risky.
  - Feature flags + portability warnings from day 0: adds surface area to the public API, SPI, and all three provider adapters for zero demonstrated customer value. Re-evaluate if real evidence of need emerges.

## Decision 8: Configuration-only portability
- Decision: Provider selection and environment differences are configuration-only for the portable contract. Provider-specific opt-ins SHOULD be config-driven when possible.
- Rationale: Enables "deploy anywhere" without code changes.
- Alternatives considered:
  - Provider conditionals in user code: defeats purpose.

## Decision 9: Testing approach
- Decision: Provide a shared contract test suite and run it against each adapter.
- Rationale: Portability is only credible if verified.
- Alternatives considered:
  - Only unit tests: insufficient to validate real provider behaviors.

## Decision 10: Portable query expression syntax
- Decision: Use a SQL-subset WHERE clause syntax with named `@paramName` parameters and five portable functions.
- Rationale: SQL WHERE syntax is familiar to most developers and is natively supported by Cosmos DB (SQL API) and Spanner (GoogleSQL). DynamoDB supports it via PartiQL. A common subset avoids inventing a new DSL while remaining translatable to all three providers. See `query-filter-research.md` for the full 956-line analysis.
- Alternatives considered:
  - Builder/fluent API only (no string syntax): less expressive for complex boolean logic, harder to compose dynamically, worse developer ergonomics for ad-hoc queries.
  - Provider-native passthrough only (status quo): defeats the "write once, run anywhere" goal for queries. Developers must learn three different expression languages.
  - Full SQL (SELECT, FROM, WHERE, ORDER BY, GROUP BY): too ambitious for MVP. ORDER BY and aggregations are not portable to DynamoDB. The WHERE-only subset covers the core filtering use case.
  - LINQ-style expression trees: Java lacks LINQ; would require heavy bytecode manipulation or annotation processing.

## Decision 11: DynamoDB query backend — PartiQL over native expressions
- Decision: Use DynamoDB PartiQL (`executeStatement`) as the backend for portable query expressions, replacing the current Scan + FilterExpression approach.
- Rationale: PartiQL provides SQL-like syntax that maps closely to the portable expression language, simplifying translation. Named `@param` parameters translate to positional `?` parameters. Field references need only table name quoting. Performance is equivalent per AWS documentation. The native Scan + FilterExpression approach requires a completely different parameter model (`:value` prefixed), expression attribute names (`#name` for reserved words), and a separate expression syntax.
- Alternatives considered:
  - Keep Scan + FilterExpression: requires a fundamentally different translator with separate attribute naming/value systems. More complex to maintain. Does not support future SQL-like features (projections, subqueries).
  - Use DynamoDB Query API: requires knowing the key schema and building KeyConditionExpression separately. Only works when filtering on the partition key + sort key. Not suitable as a general portable query backend.

## Decision 12: Portable function set
- Decision: Five portable functions available on all providers: `starts_with`, `contains`, `field_exists`, `string_length`, `collection_size`.
- Rationale: These five functions have direct equivalents in all three providers (see operator/function matrix in `query-filter-research.md`). Translation is straightforward:
  - `starts_with` → `STARTSWITH` (Cosmos), `begins_with` (DynamoDB PartiQL), `STARTS_WITH` (Spanner)
  - `contains` → `CONTAINS` (Cosmos), `contains` (DynamoDB PartiQL), `STRPOS(...) > 0` (Spanner)
  - `field_exists` → `IS_DEFINED` (Cosmos), `IS NOT MISSING` (DynamoDB PartiQL), `IS NOT NULL` (Spanner)
  - `string_length` → `LENGTH` (Cosmos), `char_length` (DynamoDB PartiQL), `CHAR_LENGTH` (Spanner)
  - `collection_size` → `ARRAY_LENGTH` (Cosmos), `size` (DynamoDB PartiQL), `ARRAY_LENGTH` (Spanner)
- Alternatives considered:
  - Larger function set including `ends_with`, `LOWER`, `UPPER`, regex: not supported on DynamoDB. Moved to capability-gated features.
  - Smaller function set (operators only, no functions): too restrictive for real filtering use cases.

## Decision 13: Expression representation — parsed AST vs string passthrough
- Decision: Parse portable expressions into a typed AST (sealed interface hierarchy), then translate the AST to each provider's native string.
- Rationale: An AST enables validation before execution (missing params, unsupported functions, malformed syntax), makes translation a clean tree-walk, and supports future features like expression optimization or static analysis. The parser is a simple hand-written recursive-descent parser (no external dependencies).
- Alternatives considered:
  - Regex-based string rewriting: fragile, cannot handle nested parentheses or operator precedence correctly, no validation.
  - Direct string passthrough with provider-specific formatting: would require each provider to re-parse the expression, duplicating effort.
  - ANTLR or other grammar generator: adds a build-time dependency and generated code. The grammar is simple enough (WHERE clause subset) that a hand-written parser is straightforward and more maintainable.

## Decision 14: Native expression mode
- Decision: `QueryRequest` gains a separate `nativeExpression` field (mutually exclusive with `expression`). When `nativeExpression` is set, the expression is passed through to the provider without translation.
- Rationale: Developers need an escape hatch for provider-specific query features (`LIKE` on Cosmos, regex on Spanner, DynamoDB-specific PartiQL). A separate field prevents accidental cross-provider execution and makes the non-portable intent explicit in code.
- Alternatives considered:
  - A flag on the existing `expression` field (e.g., `isNative=true`): less explicit, easy to forget, and mixes portable and native expressions in the same field.
  - A separate `nativeQuery()` method on `MulticloudDbClient`: changes the client interface. Keeping it in `QueryRequest` preserves the existing client API shape.

## Decision 15: Capability-gated query features
- Decision: Features available on only some providers (`LIKE`, `ORDER BY`, `ends_with`, regex, `LOWER`/`UPPER`) are guarded by new `Capability` constants. The expression validator checks capabilities at translation time and fails fast with a typed error if the feature is unsupported.
- Rationale: Follows the constitution's capability-based API principle. Developers can check capabilities before building expressions, and get clear errors if they use unsupported features.
- Alternatives considered:
  - Silently ignoring unsupported features: violates the "no false promises" principle.
  - Throwing at execution time (after sending to provider): too late; the error should be caught before any I/O.

## Appendix: Java provider semantics (Cosmos v4, DynamoDB v2, Spanner) and what can be normalized

This appendix is **non-normative**. It records Java SDK behaviors that impact the portable contract, focusing on:
- pagination / continuation tokens
- retries / timeouts
- cancellation

### Portable contract guidance (what the SDK can safely promise)

- **Continuation tokens are opaque and provider-specific**
  - Treat `Query.continuation_token` and `QueryPage.continuation_token` as opaque bytes encoded to a string.
  - The token MUST only be used with the *same provider*, *same resource*, and *logically same query* (expression + parameters + index/ordering semantics).
  - Tokens may be large and may contain provider state; do not parse them and do not log them by default.

- **`page_size` is a preference, not a guarantee**
  - Treat `Query.page_size` as “preferred maximum items per page”. Providers may return fewer (or sometimes more) items.
  - Callers must rely on `continuation_token` (when supported) to resume rather than assuming fixed-size pages.

- **Retries must be idempotency-aware and avoid “double retry”**
  - Prefer configuring provider SDK retry knobs rather than wrapping everything in an additional retry loop.
  - If the portable SDK adds retries, it MUST only do so for operations the adapter can prove are idempotent under the request options.

- **Timeout and cancellation are best-effort**
  - A portable “deadline” should be treated as best-effort cancellation: it may stop the *caller’s wait* before the provider stops work.
  - Streaming operations can surface errors during iteration; cancellation can return partial results.

### Pagination / continuation tokens

#### Azure Cosmos DB (Java SDK v4: `com.azure:azure-cosmos`)

- Queries return paged results via `CosmosPagedFlux<T>` / `CosmosPagedIterable<T>`.
- The SDK supports resuming by token using `byPage(continuationToken)` and `byPage(continuationToken, preferredPageSize)`.
- The page size parameter is explicitly “preferred”; the service may or may not honor it.
- Cosmos continuation tokens are opaque strings. They can be bounded in size via query request options (continuation token limit), but the contract must still treat them as non-portable.

**Normalization implication**: Cosmos can implement `Query.continuation_token` natively.

##### Bounded Cosmos query consumption

**Decision:** Keep the synchronous portable API, but own one `CosmosAsyncClient`
and consume query responses with
`byPage(token, size).take(1, true).blockFirst()` (using `byPage(size)` initially).
Both native and translated query paths share this boundary. Point operations
block on the same client's native Monos; close still disposes
one native client. Change-feed consumption retains the synchronous native bridge
and its prefetch-page budget of one; this is not a feed redesign.

The old `CosmosPagedIterable` path uses Reactor's `toIterable(1)`. Its
`BlockingIterable.next()` requests the replacement page before returning the
current one, and leaving a for-each loop does not cancel. `Mono.next()` alone
would still request unbounded demand. The explicit `take(1, true)` bounds the
immediate upstream page demand and cancels after delivery. Set native
`maxBufferedItemCount` to one independently of the public page size: zero or a
negative value selects a native default, not "off"; a positive budget still
normalizes to a minimum native page prefetch of one.

**Critical limitation: this does not meet a zero-unnecessary-request goal.**
With the pinned `azure-cosmos` 4.82.0, a strict loopback HTTPS assertion of no
subsequent document-query request failed after this implementation. The native
pipeline still sent the continuation request for an unconsumed page. In a
three-response fixture with an empty middle response, the first public query
sent all three document queries while returning only the first public page;
resuming then sent the latter two again. Both direct/native and translated
paths reproduced this. Native empty-page processing combines the empty response
and final nonempty response on resume, which is necessary work for that returned
page, unlike fetching them speculatively during the first call.

Native source facts from the published 4.82.0 sources:

- `RxDocumentClientImpl.createQuery` uses an uncapped
  `flatMap(result -> Mono.just(result))` around the diagnostics merge; the
  execution-context merge and native paginator introduce further demand.
- `Paginator.getPaginatedQueryResultAsObservable` uses
  `flatMapSequential(..., 1, preFetchCount)`, with a minimum prefetch of one.
- Parallel and ordered merge stages have separate buffering requirements.

Therefore the implementation targets **excessive read-ahead**, not a universal
zero-prefetch guarantee. In a long-result loopback HTTPS fixture containing
128 nonempty native responses, the original synchronous iterator sent all
128 document queries while the bounded consumer sent 2. Compare both default
and explicit public page sizes, and both native and translated query paths.
These are fixture-specific observations, not an upper bound for every query
shape or a measurement of live RU savings.

A buffer-only comparison using Spark's three-argument `CosmosPagedIterable`
constructor with page-prefetch count one, native buffering one, and no explicit
cancellation sent all 128 requests in the same fixture for all four combinations.
Buffer tuning alone therefore did not reproduce the reduction in this pinned
pipeline; the explicit one-page cancellation boundary is retained.

No supported query option found in
this pinned SDK enforces a zero-prefetch budget throughout that pipeline.
Achieving strict zero speculative requests requires a native SDK fix or supported per-query control,
then rerunning the strict Gateway request-count assertion. Do not work around
this with private-field reflection, a second query-only native client, SQL
rewriting that changes pagination, or cross-partition disablement. No public
configuration knob or dependency upgrade is introduced here.

**Evidence:** `CosmosQueryDemandTest` verifies total immediate page demand of
one, cancellation on synchronous and scheduled sources, continuation forwarding,
emitted empty-page preservation, and reactive error mapping.
`CosmosQueryGatewayTest` uses the real native SDK against an ephemeral
loopback-only HTTPS server: it reproduces iterator read-ahead, explicitly
characterizes the remaining native-prefetch limitation, and checks continuation
resumption and native empty-page semantics. Query data sends are counted
separately from account, container, partition-range, and query-plan requests.
The long-result regression compares the previous synchronous consumption pattern
against the bounded implementation and fails if speculative sends are not reduced.
Concurrent-query regressions hold query B's first HTTP response until query A
has returned its first page and cancelled its own subscription. B then completes
and resumes from its continuation token. This passes for both shared and separate
clients, and both native and translated B queries. These checks cover operation-local
cancellation in this fixture, not every possible concurrency or transport scenario.
Its server uses HTTP/1.1 fallback with the client's existing HTTP/2-enabled
Gateway configuration; HTTP/2 wire behavior and live service RU effects are
unmeasured. The fixture generates a temporary test certificate using the JDK's
`keytool`; emulator-certificate validation is disabled only for this isolated
test's loopback clients and the system property is restored afterward.
No live account, cloud request, provisioning, or billing experiment is involved.

Reproduce with:

```shell
mvn -q -pl multiclouddb-provider-cosmos -am test -Dtest=CosmosQueryDemandTest,CosmosQueryGatewayTest -Dsurefire.failIfNoSpecifiedTests=false
```

Passing this suite verifies the adapter boundary, demonstrates reduced read-ahead
in the long-result fixture, and documents the known native limitation; it must
not be reported as proof of no unnecessary requests.

#### AWS DynamoDB (AWS SDK for Java v2: `software.amazon.awssdk:dynamodb`)

- Pagination is key-based:
  - responses include a `LastEvaluatedKey` (structured map of key attribute values)
  - callers provide `ExclusiveStartKey` to continue
- There is no single “token string” in the SDK; portability requires serializing the structured key to an opaque string.
- Scan/query pagination is not a stable snapshot in the face of concurrent writes; results may be inconsistent across pages.

**Normalization implication**: Dynamo can implement `Query.continuation_token`, but only as an adapter-defined serialization of `LastEvaluatedKey`.

#### Google Cloud Spanner (Java client: `com.google.cloud:google-cloud-spanner`)

- SQL query results are streamed (`ResultSet`); there is no user-facing “page token” for row continuation.
- The Spanner client does use internal resumability mechanisms for streaming reads/queries on retry, but those are not exposed as a resume token for application-level pagination.

**Normalization implication**: Spanner should advertise a capability like “native continuation token paging: unsupported”.

### Timeouts

#### DynamoDB (AWS SDK v2)

- The AWS SDK distinguishes:
  - **total API call timeout** (covers all retries), and
  - **per-attempt timeout** (bounds each individual HTTP attempt)
- This model is important for portability: “timeout” can mean either “deadline for the whole operation” or “cap each attempt so retries remain possible”.

**Normalization implication**: a single portable timeout should map to a total-call deadline where possible, and adapters may optionally support a separate per-attempt timeout.

#### Spanner

- Spanner supports configuring deadlines per RPC (e.g., execute query, read, commit, rollback) via a call-context timeout configurator.
- This is not a single global knob; it is method/RPC-scoped.

**Normalization implication**: a portable timeout can be mapped per operation type (query vs commit), but the adapter may need to translate a single “timeout” into the relevant RPC deadline(s).

#### Cosmos

- Cosmos has explicit retry bounding for throttling via `ThrottlingRetryOptions` (see below), which effectively caps how long the client will wait and retry after 429s.
- Per-request deadlines don’t map 1:1 with Spanner RPC deadlines or AWS attempt/total timeouts; treat portable timeouts as best-effort.

### Retries

#### Cosmos: throttling and non-idempotent write retries

- Throttling (HTTP 429) retries are first-class and configurable via `ThrottlingRetryOptions`.
  - The SDK waits according to server `Retry-After`.
  - Defaults bound retries by max attempts and a max cumulative retry wait.
- Retries for non-idempotent writes are **explicitly opt-in** via `NonIdempotentWriteRetryOptions`.
  - Default is disabled.
  - Enabling can change conflict/condition-failure behavior (e.g., by using an internal tracking id); it can also increase RU/payload overhead.

**Normalization implication**: the portable contract should:
- expose throttling retry controls as a portable knob (max retry wait/attempts), and
- require explicit opt-in for “retry non-idempotent writes” (and emit portability warnings when enabled).

#### DynamoDB (AWS SDK v2)

- Retries are handled by the SDK retry strategy and interact with total/per-attempt timeouts.
- Some errors (throttling/provisioned throughput) are retryable; others (validation/conditional check failures) are not.

**Normalization implication**: adapters should use the provider’s retry strategy configuration and surface retryability through `MulticloudDbError.retryable`.

#### Spanner

- Retry settings are configured per RPC/method. Idempotent methods typically have retries configured by default; non-idempotent methods typically do not.
- Transaction contention often surfaces as `ABORTED` and is commonly retryable at the transaction level.

**Normalization implication**: the portable retry model must represent “retryable transient failures” distinctly from “conflict/condition failures”, and Spanner adapters must treat ABORTED as retryable where safe.

### Cancellation

#### Spanner cancellation gotchas

- Asynchronous read/query cancellation is best-effort and does not guarantee immediate termination; the read may still complete, fail for another reason, or return incomplete results.
- Cancelling a commit operation aborts the entire transaction.

**Normalization implication**: cancellation should be treated as a best-effort signal, and the portable SDK must document that partial results are possible for streaming reads/queries.

#### Cosmos and DynamoDB cancellation gotchas

- Both providers can surface errors during iteration over paged results (reactive paging in Cosmos; paginators/iterables in AWS). Cancellation/timeout can occur mid-stream.

**Normalization implication**: portable `query()` must be allowed to fail during page retrieval/iteration, not just at “query start”.

---

## Decision 16: SpannerConstants class

- **Decision**: Add `SpannerConstants` to `multiclouddb-provider-spanner` mirroring the structure of `CosmosConstants` and `DynamoConstants`.
- **Rationale**: FR-049 requires all hard-coded string literals in each provider to be centralized in a provider-specific constants class. The Spanner provider was missing this class.
- **Alternatives considered**: Inline constants (status quo) — violates FR-049.

---

## Decision 17: OperationNamesTest for duplicate prevention

- **Decision**: Add `OperationNamesTest` in `multiclouddb-api` that reflectively reads all `public static final String` fields in `OperationNames` and asserts no two fields share the same value.
- **Rationale**: SC-017 requires that no provider adapter re-declares a shared operation name string. A test catches duplicates at CI time. Reflective field scan avoids manually maintaining the test list.
- **Alternatives considered**: Code review only — not machine-enforceable.

---

## Decision 18: Spanner structured diagnostics

- **Decision**: Add `logItemDiagnostics` and `logQueryDiagnostics` helpers to `SpannerProviderClient`, emitting `spanner.diagnostics op=... db=... col=... itemCount=... hasMore=...` at `DEBUG` level. Spanner does not expose a per-RPC request ID at the Java client level in the same form as Cosmos activityId or DynamoDB requestId, so the log line includes `op`, `db`, `col`, and query result metrics only.
- **Rationale**: FR-051 requires DEBUG-level structured diagnostics on every successful data-plane operation. Spanner had only no-op provisioning debug logs.
- **Alternatives considered**: Skip Spanner diagnostics — violates FR-051.

---

## Decision 19: Result limit (Top N) implementation per provider

- **Decision**: Add `Integer limit` and `List<SortOrder> orderBy` to `QueryRequest.Builder`.
  - **Cosmos DB**: Render `SELECT TOP N VALUE c ...` when limit is set; append `ORDER BY c.{field} ASC/DESC` to the generated SQL.
  - **DynamoDB**: Cap page size to `Math.min(pageSize, limit)` on scan and PartiQL paths. ORDER BY capability is absent (DynamoDB PartiQL has no ORDER BY).
  - **Spanner**: Append `ORDER BY {field} ASC/DESC` and cap limit via `Math.min(pageSize, limit)` in generated GoogleSQL.
- **Rationale**: All three providers support LIMIT natively. ORDER BY is a documented capability-gated feature on Cosmos and Spanner only (absent on DynamoDB). Keeping limit and orderBy in `QueryRequest` is consistent with the existing builder pattern.
- **Alternatives considered**:
  - Client-side limit: wasteful at scale, violates spec intent.
  - Separate `LimitedQueryRequest` subtype: unnecessary complexity, breaks the existing builder pattern.

---

## Decision 20: SortOrder and SortDirection types

- **Decision**: Add `SortDirection` enum (`ASC`, `DESC`) and `SortOrder` final class (`field: String`, `direction: SortDirection`) to `multiclouddb-api` in the `com.multiclouddb.api` package.
- **Rationale**: A typed representation prevents string-based errors and supports future multi-field ORDER BY.
- **Alternatives considered**: String direction only — less type-safe, no IDE completions.

---

## Decision 21: Document TTL representation

- **Decision**: Add `Integer ttlSeconds` field to `OperationOptions`.
  - **Cosmos DB**: Set `_ttl` field on the document JSON node before writing (Cosmos evaluates `_ttl` as seconds from document creation).
  - **DynamoDB**: Add a `ttlExpiry` attribute set to `Instant.now().plus(ttlSeconds).getEpochSecond()` (epoch seconds). Attribute name defined in `DynamoConstants`.
  - **Spanner**: No native row-level TTL. Capability check at request time → `UNSUPPORTED_CAPABILITY` error.
- **Rationale**: `OperationOptions` is the established per-request options carrier. TTL is a per-request option for writes.
- **Alternatives considered**: TTL as a separate method parameter — would break all write method signatures.

---

## Decision 22: DocumentMetadata and DocumentResult return type

**Query response amendment:** both public query overloads and SPI `query` /
`queryWithTranslation` now return `OperationResponse<QueryPage>`, following the
point-operation carrier. QueryPage contains data and continuation state only.
This removes its diagnostics accessor, three-argument constructor and
withDiagnostics helper. Diagnostics retain common timing/outcome/itemCount and
available provider metadata on the response without copying the materialized page.
Pagination, token formats, ownership, errors, routing and prefetch are unchanged;
Change Feed is independent and unchanged.

**Historical decision:** the current contract uses
`OperationResponse<DocumentResult>` with common diagnostics; `result()` is null
on a read miss. The document is now a neutral Map, not ObjectNode. See the
[response migration](../../docs/guide.md#response-migration); the return-type
change requires recompilation and is not binary-compatible.

- **Decision**: Add `DocumentMetadata` class to `multiclouddb-api` with fields:
  - `Instant lastModified` (null if unavailable)
  - `Instant ttlExpiry` (null if no TTL or provider doesn't expose it)
  - `String version` (null if unavailable — ETag on Cosmos)
  Provider mappings:
  - **Cosmos DB**: ETag → `version`; `_ts` → `lastModified`.
  - **DynamoDB**: No per-item write timestamp at GetItem level; empty metadata shell.
  - **Spanner**: Empty metadata shell (commit timestamp requires schema column; deferred).
- **Decision on opt-in**: Metadata retrieval is opt-in via `OperationOptions.includeMetadata(boolean)`. Default false.
  Read return type changes: `MulticloudDbClient.read()` returns `DocumentResult` wrapping both the `ObjectNode` payload and nullable `DocumentMetadata`.
- **Rationale**: Opt-in avoids breaking existing callers. `DocumentResult` keeps backward compatibility by providing a `.document()` accessor.
- **Alternatives considered**: Always return metadata — extra provider overhead, breaks existing API contracts.

---

## Decision 23: Uniform document size enforcement (400 KB)

**Superseded for the current pre-release contract:** remove the existing 399 KiB
logical-JSON estimate because it cannot predict native size. Native SDKs/services
decide acceptance, including metadata/encoding and partial-update effects.
Retain exact input validation, with 32 nested Map/List levels below the root
(depth zero), based on DynamoDB's document limit; Cosmos allows 128 embedded
levels and Spanner stores nested values as marked STRINGs. Cursor/read parser
limits are unchanged. The original decision below is historical, not the current
implementation contract; see FR-060/061 and the guide.

- **Decision**: Add a `DocumentSizeValidator` utility in `multiclouddb-api/internal` that serializes `JsonNode` to UTF-8 bytes via `ObjectMapper.writeValueAsBytes()` and checks against `MAX_BYTES = 400 * 1024`. Validation occurs in `DefaultMulticloudDbClient` before delegating to the provider adapter — once, provider-agnostically.
- **Rationale**: DynamoDB's 400 KB limit is the lowest common denominator. Enforcing at the `DefaultMulticloudDbClient` layer means no provider adapter needs to duplicate the check. Serializing to check size is deterministic and requires no provider I/O.
- **Alternatives considered**:
  - Enforce per-provider adapter: duplicates logic, inconsistent enforcement.
  - Enforce at SPI layer: coupling SPI to a specific limit.

---

## Decision 24: Capability additions for new features

- **Decision**: Add capability constants to `Capability`:
  - `ROW_LEVEL_TTL = "row_level_ttl"` — row-level document TTL support
  - `WRITE_TIMESTAMP = "write_timestamp"` — write timestamp metadata
  - `RESULT_LIMIT = "result_limit"` — Top N result limiting (all three providers support this)
- **Rationale**: Follows the constitution's capability-based API principle. FR-054 and FR-057 explicitly require capability gating.
- Provider support matrix (new caps):

  | Capability | Cosmos | DynamoDB | Spanner |
  |---|---|---|---|
  | `ROW_LEVEL_TTL` | ✅ | ✅ | ❌ |
  | `WRITE_TIMESTAMP` | ✅ | ❌ | ✅ |
  | `ORDER_BY` | ✅ (existing) | ❌ (existing) | ✅ (existing) |
  | `RESULT_LIMIT` | ✅ | ✅ | ✅ |
