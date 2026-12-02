# Multicloud DB SDK - Developer Guide

Comprehensive reference for the Multicloud DB SDK's key management, CRUD operations,
query DSL, and provider-specific storage behavior. For a quick-start tutorial
and architecture overview, see the [Getting Started](getting-started.md) guide. For the
portable API surface and error mapping reference, see
[Compatibility](compatibility.md).

The Map boundary accepts null, boolean, string, supported finite numbers, Lists
and string-keyed Maps. Binary/embedded objects are not supported inputs.
Applications may explicitly map bytes to ordinary text; the SDK does not infer
or decode Base64. Do not mutate input containers during a synchronous write;
the SDK neither mutates nor retains them after return. See the
[provider mapping table](#provider-mapping-and-serialization)
for the existing per-provider schema and numeric limitations.

---

## Table of Contents

- [Key & Partition Key](#key--partition-key)
  - [The Key Model](#the-key-model)
  - [When to Use Each Key Form](#when-to-use-each-key-form)
  - [Provider Storage Mapping](#provider-storage-mapping)
    - [Azure Cosmos DB](#azure-cosmos-db)
    - [Amazon DynamoDB](#amazon-dynamodb)
    - [Google Cloud Spanner](#google-cloud-spanner)
  - [Partition Key Strategy Guide](#partition-key-strategy-guide)
  - [Why MulticloudDbKey Is an Explicit Parameter](#why-multiclouddbkey-is-an-explicit-parameter)
- [Resource Addressing](#resource-addressing)
  - [Provider Physical Mapping](#provider-physical-mapping)
  - [Database-per-Tenant Pattern](#database-per-tenant-pattern)
  - [Provisioning Resources with provisionSchema()](#provisioning-resources-with-provisionschema)
- [CRUD Semantics](#crud-semantics)
  - [Application-owned mapping](#application-owned-mapping)
  - [create - Insert Only](#create---insert-only)
  - [read - Point Read](#read---point-read)
  - [update - Replace Existing](#update---replace-existing)
  - [upsert - Create or Replace](#upsert---create-or-replace)
  - [delete - Idempotent Delete](#delete---idempotent-delete-silent-on-missing-key)
  - [Document Field Injection](#document-field-injection)
- [Query DSL](#query-dsl)
  - [Portable Expressions](#portable-expressions)
  - [Parameter Binding](#parameter-binding)
  - [Portable Functions](#portable-functions)
  - [Pagination (Continuation Tokens)](#pagination-continuation-tokens)
  - [Full Scan (No Filter)](#full-scan-no-filter)
  - [Expression-Based Filtering](#expression-based-filtering)
  - [Multi-Condition Queries](#multi-condition-queries)
  - [Native Expression Passthrough](#native-expression-passthrough)
  - [Translation Pipeline](#translation-pipeline)
- [Querying with Partition Keys](#querying-with-partition-keys)
  - [Why Partition Keys Matter for Queries](#why-partition-keys-matter-for-queries)
  - [Combining Expression Filters with Key Design](#combining-expression-filters-with-key-design)
  - [Partition-Scoped Queries with QueryRequest.partitionKey()](#partition-scoped-queries-with-queryrequestpartitionkey)
- [Multi-Tenant Architecture Patterns](#multi-tenant-architecture-patterns)
- [Error Handling](#error-handling)
- [Result Set Control](#result-set-control)
  - [Checking Capabilities](#checking-capabilities)
  - [Limiting Results](#limiting-results)
  - [Ordering Results](#ordering-results)
  - [Combining with Native Expressions](#combining-with-native-expressions)
- [Change Feeds](#change-feeds)
  - [When to use change feeds](#when-to-use-change-feeds)
  - [The three primitives](#the-three-primitives)
  - [Provider provisioning prerequisites](#provider-provisioning-prerequisites)
  - [Reading a change feed (single-thread)](#reading-a-change-feed-single-thread)
  - [Persisting cursors across restarts](#persisting-cursors-across-restarts)
  - [Recovering from an expired cursor](#recovering-from-an-expired-cursor)
  - [Multi-threaded pattern (one worker per cursor)](#multi-threaded-pattern-one-worker-per-cursor)
  - [Provider semantics & caveats](#provider-semantics--caveats)
- [Extending change-feed history beyond 24 hours](#extending-change-feed-history-beyond-24-hours)
  - [Fail-fast capability gate](#fail-fast-capability-gate)
  - [How the opt-in is honoured](#how-the-opt-in-is-honoured)
  - [Cost callout — read before opting in](#cost-callout--read-before-opting-in)
- [Document TTL (Time-to-Live)](#document-ttl-time-to-live)
  - [Prerequisite: Enable Container-Level TTL](#prerequisite-enable-container-level-ttl)
  - [Writing with TTL](#writing-with-ttl)
  - [Checking TTL Support](#checking-ttl-support)
- [Document Metadata](#document-metadata)
  - [Reading Metadata](#reading-metadata)
  - [Provider Metadata Availability](#provider-metadata-availability)
  - [System Property Stripping](#system-property-stripping)
- [Document Size Enforcement](#document-size-enforcement)
- [Provider Diagnostics](#provider-diagnostics)
  - [Point Diagnostics](#point-diagnostics)
  - [Query Diagnostics](#query-diagnostics)
  - [Populated Fields by Operation](#populated-fields-by-operation)
  - [Response Migration](#response-migration)
  - [Estimating Cost from Diagnostics](#estimating-cost-from-diagnostics)
  - [Checking Spanner Billing](#checking-spanner-billing)
  - [Structured Logging](#structured-logging)
- [Customizing the User-Agent](#customizing-the-user-agent)
  - [Why Set a Suffix?](#why-set-a-suffix)
  - [Configuring the Suffix](#configuring-the-suffix)
  - [Resulting Header Format](#resulting-header-format)
  - [Validation Rules](#validation-rules)

---

## Key & Partition Key

### The Key Model

Every document stored through Multicloud DB is identified by a **`MulticloudDbKey`** - a portable
representation of the minimum key material needed to uniquely identify a record
across all three supported providers.

```java
import com.multiclouddb.api.MulticloudDbKey;

// 1. Simple partition-key-only key
MulticloudDbKey simple = MulticloudDbKey.of("order-123");

// 2. Partition key + sort key
MulticloudDbKey partitioned = MulticloudDbKey.of("customer-456", "order-123");

// 3. Partition + sort + composite components (future extensibility)
MulticloudDbKey composite = MulticloudDbKey.of("customer-456", "order-123",
    Map.of("region", "us-east", "year", "2025"));
```

The three fields:

| Field | Type | Required | Purpose |
|-------|------|----------|---------|
| `partitionKey` | `String` | **Yes** (must be non-empty) | Distribution/hash key that determines which physical partition stores the item |
| `sortKey` | `String` | No (nullable) | Item identifier within a partition; maps to DynamoDB sort/range key, Cosmos DB `id`, or Spanner's second primary-key column |
| `components` | `Map<String,String>` | No (empty by default) | Additional composite key dimensions (extensibility) |

### When to Use Each Key Form

#### `MulticloudDbKey.of(partitionKey)` - Simple Key

Use when each document is independent and you don't need to group or co-locate
related documents.

```java
// A standalone configuration document
MulticloudDbKey configKey = MulticloudDbKey.of("app-settings");
client.upsert(address, configKey, settingsDoc);
```

**Provider behavior:**
- **Cosmos DB**: Uses `partitionKey` as **both** the document id and the partition key
  (effectively a single-partition-per-document layout).
- **DynamoDB**: Uses `partitionKey` as the hash key only - no sort key is written.
- **Spanner**: Uses `partitionKey` as both the `partitionKey` column and the `sortKey` column.

**Best for**: Lookup tables, configuration documents, singleton records.

#### `MulticloudDbKey.of(partitionKey, sortKey)` - Partition Key + Sort Key

Use when documents naturally belong to a group and you want to co-locate them
for efficient querying. The `partitionKey` defines the co-location group;
the `sortKey` uniquely identifies the document within the partition.

```java
// Positions within a portfolio - portfolioId is the partition key
MulticloudDbKey positionKey = MulticloudDbKey.of("portfolio-alpha", "position-001");

// Orders within a customer - customerId is the partition key
MulticloudDbKey orderKey = MulticloudDbKey.of("customer-456", "order-789");

// Events within a session - sessionId is the partition key
MulticloudDbKey eventKey = MulticloudDbKey.of("session-abc", "event-42");
```

**Provider behavior:**
- **Cosmos DB**: `sortKey` → document's `id` field; `partitionKey` → stored as the
  `partitionKey` field and used as the Cosmos DB partition key value. Documents
  sharing the same `partitionKey` value are co-located in the same logical partition.
- **DynamoDB**: `partitionKey` → hash key attribute (`"partitionKey"`); `sortKey` → sort key
  attribute (`"sortKey"`). Together they form the composite primary key.
- **Spanner**: `partitionKey` → `partitionKey` column; `sortKey` → `sortKey` column.
  Both form the composite primary key.

**Best for**: Parent-child relationships, multi-tenant data, event streams,
any scenario where you frequently query "all items within group X."

#### `MulticloudDbKey.of(pk, pk)` - Partition Key Equals Sort Key

A common pattern where the document's sort key equals its partition key. Each
document occupies its own partition. This is the simplest layout and is
appropriate when you don't need to group documents.

```java
// Each portfolio is its own partition
MulticloudDbKey portfolioKey = MulticloudDbKey.of("portfolio-alpha", "portfolio-alpha");
```

**Provider behavior**: Identical to `MulticloudDbKey.of(partitionKey, sortKey)` with an explicit
sort key value, but every document is in its own partition (no co-location).

**Best for**: Top-level entities (tenants, portfolios, users) where you access
documents primarily by their ID rather than querying within a group.

### Provider Storage Mapping

The `MulticloudDbKey` type is **portable** - you write `MulticloudDbKey.of(partitionKey, sortKey)` and each
provider maps it to its native key model. Here's exactly what happens in each:

#### Azure Cosmos DB

```
MulticloudDbKey.of("portfolio-alpha", "pos-1")
         │                  │
         ▼                  ▼
   ┌──────────────────────────────┐
   │  Cosmos DB Container         │
   │                              │
   │  Document JSON:              │
   │  {                           │
   │    "id": "pos-1",            │  ← key.sortKey()
   │    "partitionKey": "portfolio-alpha", │  ← key.partitionKey()
   │    ... other fields ...      │
   │  }                           │
   │                              │
   │  Point read uses:            │
   │    container.readItem(       │
   │      "pos-1",                │  ← sortKey (document id)
   │      new PartitionKey(       │
   │        "portfolio-alpha")    │  ← partitionKey value
   │    )                         │
   └──────────────────────────────┘
```

If `key.sortKey()` is null (i.e., `MulticloudDbKey.of(partitionKey)` was used), Cosmos uses
`key.partitionKey()` as both the document id and the partition key. This means every
document gets its own logical partition.

> **Note**: The container must be created with `/partitionKey` as the partition
> key path. The SDK merges a `"partitionKey"` field into the JSON document
> automatically before upsert.

#### Amazon DynamoDB

```
MulticloudDbKey.of("portfolio-alpha", "pos-1")
         │                  │
         ▼                  ▼
   ┌──────────────────────────────┐
   │  DynamoDB Table              │
   │  (database__collection)      │
   │                              │
   │  Item attributes:            │
   │    "partitionKey": "portfolio-alpha" │  ← Hash key (partition key)
   │    "sortKey":      "pos-1"   │  ← Sort key (range key)
   │    ... other attributes ...  │
   │                              │
   │  Point read uses:            │
   │    GetItem with:             │
   │      { "partitionKey": "portfolio-alpha", │
   │        "sortKey": "pos-1" }  │
   └──────────────────────────────┘
```

If `key.sortKey()` is null, no `"sortKey"` attribute is written or used in
reads. The table must be created with only a `"partitionKey"` hash key.

> **Note**: DynamoDB has no native "database" concept. The `ResourceAddress`
> database and collection are composed into a single table name using the
> pattern `database__collection` (double underscore separator).

#### Google Cloud Spanner

```
MulticloudDbKey.of("portfolio-alpha", "pos-1")
         │                  │
         ▼                  ▼
   ┌──────────────────────────────┐
   │  Spanner Table               │
   │                              │
   │  Row columns:                │
   │    partitionKey: "portfolio-alpha" │  ← Primary key col 1
   │    sortKey:      "pos-1"     │  ← Primary key col 2
   │    ... other columns ...     │
   │                              │
   │  Point read uses:            │
   │    SELECT * FROM table       │
   │    WHERE partitionKey = @pk  │
   │      AND sortKey = @sk       │
   └──────────────────────────────┘
```

If `key.sortKey()` is null, `sortKey` defaults to `key.partitionKey()` - giving a
composite primary key of `(pk, pk)`. Spanner always requires both columns
because the table DDL defines `PRIMARY KEY (partitionKey, sortKey)`.

### Partition Key Strategy Guide

Choosing the right partition key is the most important design decision for
performance and scalability. Here are common strategies:

| Strategy | Key Pattern | When to Use | Example |
|----------|------------|-------------|---------|
| **Entity-per-partition** | `MulticloudDbKey.of(pk, pk)` | Simple lookups, no parent-child queries | Tenants, configuration docs |
| **Parent-child grouping** | `MulticloudDbKey.of(parentId, childId)` | Query all items within a parent | Positions within a portfolio |
| **Tenant isolation** | `MulticloudDbKey.of(tenantId, docId)` | Multi-tenant with per-tenant queries | SaaS applications |
| **Time-based grouping** | `MulticloudDbKey.of(dateKey, eventId)` | Time-range queries, event streams | Logs partitioned by `2025-03` |
| **Category grouping** | `MulticloudDbKey.of(category, itemId)` | Filtered queries within a category | Products by department |
| **Composite** | `MulticloudDbKey.of(compositeValue, id)` | Multiple dimensions in partition | `region#category` |

#### Choosing Between Entity-per-Partition and Grouped Partitions

**Entity-per-partition** (`MulticloudDbKey.of(pk, pk)`):
- Every document gets its own partition
- Optimal for point reads - always a single-partition operation
- Queries for "all items of type X" require a **cross-partition scan**
- Works well when you don't need to query within groups

**Grouped partitions** (`MulticloudDbKey.of(parentId, childId)`):
- Related documents share a partition
- Point reads still work (the SDK resolves the full key)
- Queries within the group can be **partition-scoped** - much more efficient
- Requires knowing the partition key value at query time

**Rule of thumb**: If you frequently query "give me all X within Y", use Y
as the partition key. If you only read documents by their ID, use the
entity-per-partition pattern.

---

### Why MulticloudDbKey Is an Explicit Parameter

Every CRUD operation requires an explicit `MulticloudDbKey` parameter - the SDK never
extracts key material from the document body. This is a deliberate design
choice.

**Why not extract from the document?**

Some database SDKs (notably the Azure Cosmos DB Java SDK) can extract the
partition key and document ID automatically because the container's metadata
tells the SDK which JSON path holds the partition key, and `id` is a fixed
Cosmos convention. Multicloud DB cannot replicate this approach portably because the
key field names differ across providers.

When a provider writes a document, it injects key fields using **different
names**:

| Provider | `MulticloudDbKey.partitionKey()` stored as | `MulticloudDbKey.sortKey()` stored as |
|----------|-------------------------------|---------------------------|
| **Cosmos DB** | `partitionKey` (custom field) | `id` (built-in Cosmos field) |
| **DynamoDB** | `partitionKey` (hash key attribute) | `sortKey` (range key attribute) |
| **Spanner** | `partitionKey` (primary key column) | `sortKey` (primary key column) |

This means the native stored document in **Cosmos DB** looks like:

```json
{"id": "pos-42", "partitionKey": "tenant-1", "name": "Alpha Fund"}
```

while the native item in **DynamoDB** looks like:

```json
{"sortKey": "pos-42", "partitionKey": "tenant-1", "name": "Alpha Fund"}
```

Point-read projection is separate: Cosmos removes root `id` and `partitionKey`,
whereas DynamoDB retains its key attributes. See
[system property stripping](#system-property-stripping); the returned shapes
are not identical merely because all payloads now use Maps.

A convention-based overload - `upsert(address, document)` - would need to look
for `sortKey` on DynamoDB/Spanner but `id` on Cosmos DB. That requires
provider-aware extraction logic in what is supposed to be a provider-agnostic
interface, which defeats the purpose of a portable abstraction.

**Additional reasons for the explicit MulticloudDbKey design:**

| Concern | Explicit MulticloudDbKey | Extracted from Document |
|---------|-------------|------------------------|
| **`read()` / `delete()`** | Works - no document needed | Impossible - no document to extract from |
| **Consistency** | All 5 operations use the same signature pattern | Writes differ from reads/deletes |
| **Compile-time safety** | Missing key = compiler error | Missing field = runtime error in provider |
| **Key ≠ document** | Key can differ from document fields (remapping, replication) | Key must match document content |
| **Source of truth** | Key is authoritative; providers overwrite document fields | Ambiguous when key fields and document disagree |

The explicit MulticloudDbKey keeps the API **uniform** (same pattern for all operations),
**safe** (compiler-enforced), and **portable** (no provider-specific field name
assumptions). Each provider maps the MulticloudDbKey to its native key representation
internally - application code never needs to know which field name is used on
which backend.

---

## Resource Addressing

A `ResourceAddress` identifies the target database and collection for any
operation:

```java
import com.multiclouddb.api.ResourceAddress;

ResourceAddress addr = new ResourceAddress("my-database", "my-collection");
```

Both `database` and `collection` are required (non-empty strings). The portable
address maps to physical storage differently per provider.

### Provider Physical Mapping

| Part | Cosmos DB | DynamoDB | Spanner |
|------|-----------|----------|---------|
| `database` | Cosmos database name | Encoded into table name | N/A (database set in config) |
| `collection` | Cosmos container name | Encoded into table name | Spanner table name |
| **Physical** | `database / container` | Table: `database__collection` | Table within the configured DB |

#### Cosmos DB

Each `ResourceAddress` maps to a separate Cosmos DB **database** and
**container**. This provides true database-level isolation between tenants.

```
ResourceAddress("acme-risk-db", "portfolios")
  → Cosmos DB database: "acme-risk-db"
  → Cosmos container:   "portfolios"
```

#### DynamoDB

Since DynamoDB has no native database concept, the database dimension is encoded
into the table name using a double-underscore separator:

```
ResourceAddress("acme-risk-db", "portfolios")
  → DynamoDB table: "acme-risk-db__portfolios"
```

#### Spanner

Spanner uses the database configured at client creation time. The `database`
dimension in `ResourceAddress` is not used for physical addressing (Spanner has
a single database per client). Only the `collection` maps to a table name.

```
ResourceAddress("acme-risk-db", "portfolios")
  → Spanner table: "portfolios" (within the configured database)
```

### Database-per-Tenant Pattern

A common architecture for multi-tenant SaaS applications is to give each tenant
its own logical "database" using `ResourceAddress`:

```java
public ResourceAddress addressFor(String tenantId, String collection) {
    String database = tenantId + "-risk-db";
    return new ResourceAddress(database, collection);
}

// Tenant "acme-capital" accessing their portfolios:
ResourceAddress acmePortfolios = addressFor("acme-capital", "portfolios");
// → Cosmos: database="acme-capital-risk-db", container="portfolios"
// → DynamoDB: table="acme-capital-risk-db__portfolios"
// → Spanner: table="portfolios" (single database)
```

This pattern provides **complete data isolation** at the database level for
Cosmos DB and at the table level for DynamoDB - without any provider-specific
code.

### Provisioning Resources with `provisionSchema()`

When your application starts, it typically needs to ensure that all required
databases and containers/tables exist. The SDK provides `provisionSchema()` to
do this efficiently in a single call - with internal parallelism so that
application code does not need to manage threading.

```java
import java.util.*;

// Define the full schema: database name → list of collections
Map<String, List<String>> schema = new LinkedHashMap<>();
schema.put("admin-db",    List.of("tenants"));
schema.put("acme-risk-db", List.of("portfolios", "positions", "risk_metrics", "alerts"));
schema.put("shared-db",    List.of("market_data"));

// Provision everything - databases then containers, both phases in parallel
client.provisionSchema(schema);
```

**How it works internally:**

1. **Phase 1 - Databases**: All databases are created concurrently using a
   bounded thread pool (max 10 threads). The SDK waits for all database
   creations to complete before proceeding.
2. **Phase 2 - Containers**: All containers/tables are created concurrently
   using the same thread pool.

This two-phase approach ensures that databases exist before their containers
are created, while maximising throughput within each phase.

**Provider behavior:**

| Provider | Database Phase | Container/Table Phase |
|----------|---------------|----------------------|
| **Cosmos DB** (cloud) | Creates via Azure Resource Manager SDK (parallel) | Creates via data-plane `createContainerIfNotExists` (parallel) |
| **Cosmos DB** (emulator) | Creates via data-plane `createDatabaseIfNotExists` (parallel) | Creates via data-plane `createContainerIfNotExists` (parallel) |
| **DynamoDB** | No-op (no native database concept) | Creates tables named `database__collection` (parallel), waits for ACTIVE |
| **Spanner** | No-op (database configured at client construction) | Creates tables with DDL (parallel) |

**When to use `provisionSchema()` vs individual calls:**

| Approach | Use When |
|----------|----------|
| `provisionSchema(schema)` | Provisioning multiple databases/containers at startup - the SDK handles all parallelism |
| `ensureDatabase(name)` | Creating a single database on demand (e.g., new tenant onboarding) |
| `ensureContainer(address)` | Creating a single container on demand |

Providers may override `provisionSchema()` with provider-specific optimisations,
but the default SPI implementation works correctly for all providers.

---

## CRUD Semantics

These examples describe the coordinated development Map API and use
`import java.util.Map;`. Released beta callers must migrate point-read/feed
payload access and recompile; see [application-owned mapping](#application-owned-mapping).
Query Map/Object contracts and existing provider-specific update behavior are
not changed by this increment.

### Application-owned mapping

Applications explicitly map Java objects to `Map<String, Object>` and map returned
data back themselves. Multicloud does not discover POJOs, invoke a POJO mapper
or ship a mapping interface, codec hierarchy or serializer module. Separate
[JSON syntax callbacks](#application-owned-json-processing) handle cursor
persistence, not POJO mapping or provider storage encoding.

For example, use an application-configured Jackson mapper to save and read a
customer. Jackson is an optional **application dependency**, not an SDK requirement
or adapter. Applications own naming, dates, generics, coercion, unknown fields,
errors and mapper lifetime:

```java
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

ObjectMapper mapper = applicationConfiguredMapper;
Map<String, Object> fields = mapper.convertValue(customer,
        new TypeReference<Map<String, Object>>() {});
client.upsert(address, key, fields);
DocumentResult result = client.read(address, key).result();
if (result == null) throw new IllegalStateException("Document not found.");
Customer restored = mapper.convertValue(result.document(), Customer.class);
```

Keep these points in mind:

- Check for a null result before mapping a missing point read; see
  [migration details](#migrating-from-beta2).
- Accepted numeric input types do not guarantee identical precision across
  providers; see [supported values and numeric precision](#supported-values-and-numeric-precision).
- Do not mutate inputs during a synchronous write; see
  [input and result ownership](#input-and-result-ownership).

#### Manual mapping

The JDK-only [PlainCustomerMapping example](https://github.com/microsoft/multiclouddb-sdk-for-java/blob/ca0011ad2d4f9555a6a5d391ed1689b7e46156ce/multiclouddb-conformance/src/test/java/com/multiclouddb/conformance/PlainCustomerMapping.java)
illustrates handwritten mapping:

```java
PlainCustomerMapping mapping = new PlainCustomerMapping();
PlainCustomerMapping.Customer customer = new PlainCustomerMapping.Customer("Grace", 7);
client.create(address, key, mapping.toMap(customer));
DocumentResult result = client.read(address, key).result();
if (result == null) throw new IllegalStateException("Document not found.");
PlainCustomerMapping.Customer restored = mapping.fromMap(result.document());
```

#### Supported values and numeric precision

The document root must be a non-null Map; create, update and upsert reject a null
root with `INVALID_REQUEST` before native I/O. Empty Maps and nested null values
remain supported. Values allow non-null string-keyed Maps, ordered Lists, Strings, Booleans, null,
and exactly **Integer, Long and Double** for numeric document inputs.
Cycles, arrays, sets, arbitrary POJOs, invalid keys
and other Number implementations fail with `INVALID_REQUEST` before native I/O.
Shared acyclic subtrees are valid. Missing keys differ from present nulls; use
`containsKey`. Equality follows JDK Map/List/Number semantics.

**Enforced write numeric contract:** supply integers as `Integer` or
`Long` within **-9,007,199,254,740,991 through +9,007,199,254,740,991, inclusive**.
`Double` must be finite and either zero or have an absolute value between
**1E-130 and 9,007,199,254,740,991, inclusive**. Both `0.0` and `-0.0` are accepted;
preservation of the zero sign is not guaranteed. The validator does not change
the input value, round, truncate, stringify, or perform a second document traversal.
These same rules apply to every numeric value in nested Maps and Lists.

The integer lowest-common-denominator (LCD) bound uses the JSON/binary64
interoperability interval in [RFC 8259 section 6](https://www.rfc-editor.org/rfc/rfc8259#section-6).
The nonzero lower bound accounts for DynamoDB's minimum numeric magnitude.
These are conservative SDK input bounds, not each service's maximum capacity.
Violations fail before provider I/O with non-retryable `INVALID_REQUEST` and
the write operation name, without including the numeric value in the error.

**Breaking migration:** Byte, Short, Float, BigInteger, BigDecimal, custom Number
implementations (including AtomicInteger/AtomicLong), and out-of-range Long/Double
are not accepted as document write inputs. Configure application-owned mapping
to produce supported values, or explicitly use String where numeric database
operations are not needed. Do not blindly call `doubleValue()` on precise numbers:
that may lose information before SDK validation. Float support requires a
separate conversion contract and is not enabled by these bounds.

The restrictions apply only to `create`, `update` and `upsert` document arguments.
Query parameters/literals, reads, query results, change feeds and cursor callbacks
do not receive this new write policy. Existing readable data can therefore fail
when resubmitted as a write, even if only an unrelated field was edited.
Original Java numeric subtypes and exact decimal precision/scale are not promised.

For fractional values, magnitude is not decimal precision: even `0.1` is not
exactly representable in binary floating point. **When exact large integers,
decimal values or scale matter, explicitly map BigInteger/BigDecimal to String
in the application and parse them on read.** Converting an already-rounded
Float/Double to String cannot recover lost precision. String storage changes
numeric comparison, ordering and aggregation semantics (for example, ordinary
string ordering places `"10"` before `"2"`).

Provider schema and representation rules still apply; see
[provider mapping and serialization](#provider-mapping-and-serialization) and
[Spanner JSON compatibility](#spanner-json-unicode-compatibility). In particular,
Spanner change feeds currently expose SDK-encoded nested Map/List fields as
marked JSON STRINGs rather than decoded containers. This is a
[known SDK portability issue](#known-spanner-nested-value-decoding-issue),
not an accepted provider limitation; the LCD write policy does not fix it.
The [write-depth contract and native size limits](#document-size-enforcement)
also apply; passing numeric validation does not establish native storage acceptance.

For example, choose String before calling the SDK:

```java
BigInteger largeInteger = new BigInteger("9007199254740993");
BigDecimal amount = new BigDecimal("123.4500");
Map<String, Object> input = Map.of(
        "largeInteger", largeInteger.toString(),
        "amount", amount.toString());
client.upsert(address, key, input);
DocumentResult result = client.read(address, key).result();
if (result == null) throw new IllegalStateException("Document not found.");
BigInteger restoredInteger = new BigInteger((String) result.document().get("largeInteger"));
BigDecimal restoredAmount = new BigDecimal((String) result.document().get("amount"));
```

Keep query/filter values consistent with the chosen String representation.

#### Input and result ownership

Callers must not mutate inputs or nested containers during the **entire
synchronous write**. The SDK neither mutates them nor retains them after return.
Point-read/feed Maps and Lists are detached and mutable. QueryPage retains an
unmodifiable list and top-level row Maps, with nested mutability. Released
numeric conversion behavior remains. Writes follow the
[32-level nesting contract and native size enforcement](#document-size-enforcement).
These detachment guarantees describe provider-returned data. Directly constructing
`DocumentResult` or `ChangeEvent` retains the supplied payload, without copying it.

#### Change-feed payloads

ChangeEvent data may be partial, a before-image, an array, a scalar or null.
Use `event.data() != null` to check for a payload. Top-level null means no
payload is available; an explicit top-level null is not a separate state.
A non-null empty Map is a payload with no included fields, and null-valued Map
entries remain present (`containsKey` distinguishes them from missing fields).
An event without data is still valid: its key, type, timestamp and provider
event ID remain available. Inspect the selected payload rather than assume a
full DTO. There is only the five-argument constructor; no separate presence
boolean or accessor is required.

| Provider | Payload selection and absence |
|---|---|
| Cosmos | Prefer `current` for create/update and `previous` for delete; use the other image when the preferred image is null/missing. Keep a supplied empty body, including AVAD tombstones. If neither image exists in an AVAD envelope, data is null while envelope/metadata identity and timestamps are retained. The existing bare-document fallback remains a payload. |
| DynamoDB | Use the native `hasNewImage()` / `hasOldImage()` presence flags for the selected image (new for create/update, old for delete). An absent SDK auto-constructed empty map becomes null; a supplied empty image remains an empty Map. A native `NULL` attribute remains a null-valued field, not an absent image. |
| Spanner | Respect `value_capture_type` and modification type: `NEW_VALUES` / `NEW_ROW` do not collect old images, so delete data is null even when `old_values` is `{}`. Modes collecting old values can supply a delete before-image. Missing fields, SQL null and selected JSON null produce null; a collected `{}` or an object emptied by `FIELD_DATA` filtering remains an empty Map. Existing numeric decoding/filtering is unchanged. |

For Cosmos AVAD DELETE, an absent `previous` with a supplied empty `current`
still yields `{}`. This indicates a supplied event payload, not proof of a
captured document image, before-image, completeness, or post-image. Missing
both bodies yields null; a supplied nonempty fallback body remains available.

For Spanner updates in old-and-new capture modes, a missing/SQL-null new image
retains the existing old-image fallback; a selected JSON null is not replaced
with another image. If capture metadata is absent or unrecognized, the reader
retains its legacy available-field selection rather than guessing a new mode.
See [Spanner capture types](https://cloud.google.com/spanner/docs/change-streams#value-capture-type).
These rules normalize available native images, not a guarantee of complete
post-images for every event or native configuration.

#### Migrating from beta.2

Against released API **0.1.0-beta.2**, write payload arguments remain Maps,
`DocumentResult.document()` changes from ObjectNode to Map, and
`ChangeEvent.data()` changes from JsonNode to Object. Calls now return common
responses as described in [Response Migration](#response-migration); a missing
point read has a null result inside its non-null response. QueryPage retains
`List<Map<String, Object>>`, including nested
scalar/array values and existing unsupported top-level result errors.

Some no-image change-feed paths that previously synthesized an empty object or
returned a Cosmos transport envelope now return `data() == null`. The earlier
API already allowed null data; this is an image-normalization change, not newly
permitted nullability. Check `event.data() != null` before mapping a payload.
A supplied non-null empty Map still represents a payload without fields, and
`containsKey` distinguishes a null-valued field from an absent field. Events
without a payload still retain their key/type/timestamp/provider event ID.

**Breaking input validation:** values previously implicitly serialized by a
provider mapper (sets, arrays, POJOs, enums, UUIDs, dates and custom Number
implementations) and non-finite floating-point values are now rejected with
`INVALID_REQUEST`. Explicitly map them to the supported Map/List/scalar vocabulary
in the application; there is no implicit `toString()` fallback. A null document
root is also invalid for create/update/upsert; empty Maps and nested nulls remain valid.
Numeric writes now accept only Integer, Long and Double within the
[supported numeric bounds](#supported-values-and-numeric-precision), including
nested values. Previously accepted numeric types or out-of-range values must be
explicitly mapped by the application before writing.

Write nesting is now limited to **32 Map/List levels below the root Map**, rather
than the previous 1000-container traversal limit that included the root. The
existing 399 KiB logical-size estimate has been removed; native size rejection
may happen after I/O and differs by provider. See
[exact validation and native size limits](#document-size-enforcement).
Cursor and read/query/feed parser limits are unchanged.

The API no longer supplies Jackson transitively for compilation or through JPMS.
Applications that use Jackson must declare their own Jackson dependencies and
appropriate `requires` directives (for example, `requires com.fasterxml.jackson.databind;`).
For the Jackson examples in this guide, add an application dependency:

```xml
<dependency>
    <groupId>com.fasterxml.jackson.core</groupId>
    <artifactId>jackson-databind</artifactId>
    <version>2.18.6</version>
</dependency>
```

Use the [source-installed module versions](getting-started.md#2-add-dependencies)
for this development API; installing the reactor does not change a consumer's
explicit release dependency. Applications choose and maintain their own JSON
libraries; provider-private JSON libraries no longer participate in that mediation.

Spanner uses internal, relocated Gson 2.15 for stored JSON, field metadata and
change-stream parsing. This does not add a JSON-library requirement to the common API.

Cursor persistence now takes explicit callbacks: `cursor.toToken(serialize)`
and `ChangeFeedCursor.fromToken(token, deserialize)`. Existing v1 JSON tokens
remain readable with a compatible adapter; no binary format or legacy decoder
is introduced. No client requires JSON callback configuration for construction,
CRUD, queries or in-memory cursor use. Spanner's stored/change-stream JSON is
handled internally by its provider, not application callbacks.

#### Provider mapping and serialization

| Provider | Multicloud mapping | Encoding and limitations retained |
|---|---|---|
| Cosmos | Detached request Maps; `Map.class` point reads; root-only system-field filtering | Native Cosmos JSON/wire encoding, key/id/TTL overwrite and decimal normalization. Feed bodies do not use point-read filtering |
| DynamoDB | Direct Map/List/scalar to AttributeValue and back | Native encoding; decimal or exponent N values read as Double, plain integers as Integer then Long. Plain integer overflow still fails; arbitrary-precision fidelity is not added. Native NS retains List<Double>; unsupported native binary retains null fallback |
| Spanner | Typed mutations/rows; nested Map/List values use marked JSON STRINGs; FIELD_DATA selects visible fields | Protobuf/gRPC and required persisted JSON. Accepted Integer/Long writes use INT64, Double uses FLOAT64. Previously written STRING numeric fallbacks remain Strings on read. Native BYTES rows retain Base64 text conversion |

Spanner's JSON marker, FIELD_DATA and update transaction are existing storage
contracts, not redundant serialization to remove. Change-feed images retain
native JSON representations: numeric-looking strings remain Strings, integer
tokens become Integer/Long/BigInteger according to range, and fractional or
exponential tokens become Double. `column_types` is not used to convert or
validate image values. This does not promise numerical parity with point reads
or other providers.

Spanner still binds a top-level document field with a null value as STRING null
without schema introspection; that can fail for a non-STRING column. Common
support for null values does not remove this native schema limitation. Nested
nulls inside marked JSON STRINGs follow the JSON representation instead.

The API does not require a JSON library. The default Cosmos, DynamoDB and Spanner
provider JARs now embed their native SDKs and Java runtime dependencies under
provider-specific `com.multiclouddb.shaded.{cosmos,dynamo,spanner}` namespaces.
Cosmos Jackson and Spanner Gson are included in this isolation boundary.
Artifact coordinates and the portable API are unchanged; there is no separate
shaded classifier to select.

API/SPI classes and SLF4J remain shared. **JNI exceptions:** Cosmos retains
`net.java.dev.jna:jna` and `jna-platform`, and Spanner retains
`org.conscrypt:conscrypt-openjdk-uber`, as normal external dependencies. Maven/Gradle
resolves these automatically; they are not `provided` dependencies. Their native
binaries use fixed Java names, so they are not relocated. Application version
mediation still applies to these exceptions: this is not complete isolation of
every native dependency. Netty/gRPC native resources are bundled with the matching
relocated loader prefixes.

Applications using a cloud SDK directly must declare that SDK themselves. Do not
import the relocated implementation packages, pass native SDK objects across the
portable API, or cast exception causes to application SDK exception classes.
Native causes are retained for diagnosis, but their class identities/names change;
use `MulticloudDbException` and its portable error category instead. Native SDK
ServiceLoader extensions, agents and reflection-based integrations targeting the
original namespaces do not automatically apply to the private copies.
This also affects public **implementation helpers on the classpath**, not just
exception causes. For example, `CosmosErrorMapper.map(CosmosException, String)`
now has a relocated native parameter in its bytecode descriptor: existing binaries
must not link against the old signature. `DynamoContinuationToken.decode(String)`
still erases to `Map`, but its values are private `AttributeValue` instances;
casting them to the application's AWS `AttributeValue` fails at runtime.
These provider packages were already unexported on JPMS. Use the portable API
instead of importing implementation helpers; no portable API signature changes.
Native SDK logger categories are relocated too; apply existing level/filter
policies to the corresponding `com.multiclouddb.shaded.<provider>` prefix.
An application `jcl-over-slf4j` bridge does not replace the providers' private
Commons Logging. With that bridge present, the private Apache HTTP clients select
`Jdk14Logger` (JUL) rather than the application's `SLF4JLog`. Without the bridge,
JUL was already the baseline. This describes adapter selection, not guaranteed
end-to-end log delivery; configure JUL/bridging explicitly for your deployment.

Some tuning keys and resource names are also relocated. Verified examples in the
current packaged artifacts are `com.multiclouddb.shaded.cosmos.io.netty.leakDetection.level`
and `com.multiclouddb.shaded.dynamo.io.netty.leakDetection.level`, plus Cosmos
`com.multiclouddb.shaded.cosmos.reactor.netty.ioWorkerCount` and
`com.multiclouddb.shaded.cosmos.reactor.netty.pool.maxConnections`.
Do not apply a blanket prefix replacement to every `io.netty`, `reactor` or
`io.grpc` setting: inspect the specific packaged constant/resource and recheck
after SDK upgrades. AWS's global execution-interceptor lookup now targets
`com/multiclouddb/shaded/dynamo/software/amazon/awssdk/global/handlers/execution.interceptors`.
Its referenced class names are private too; an application resource targeting
the original SDK is not a provider extension point.

Dynamo embeds the matched AWS STS, SSO and SSOOIDC modules needed by its default
credential chain, including profile and web-identity factory discovery. Applications
still supply their usual credential/profile/token configuration; this does not
perform SSO login or guarantee that a configured role or token is authorized.
JAR sizes increase, and embedded dependency/security updates require a new provider
release rather than an application dependency override.

Storage formats, numeric conversion, Unicode handling and cursor callbacks are
unchanged by packaging; the existing Spanner limitations below still apply.
The Java 17 classpath and explicit JPMS module names remain supported.
GraalVM native-image packaging and arbitrary native-SDK instrumentation are not
covered by this isolation change.

JPMS applications require
`com.multiclouddb.api`; opening DTO packages to an application mapper is the
application's responsibility.

For contributors, `mvn install -Punit` retains the source-level/native-mocking
test lane. Then run the existing conformance harness against installed artifacts,
outside the reactor:

```bash
mvn -f multiclouddb-conformance/pom.xml clean verify -DpackagedArtifacts
```

This forks clean and competing-dependency consumers on both classpath and
module-path, checking published POMs, class origins, services, MR-JAR selection,
JSON codecs and native loading. Standalone lanes retain only each provider's
published runtime closure and exercise public factory/error paths. AWS profile
probes exercise STS, SSO and SSOOIDC discovery with synthetic profiles and an
unexpired fake token cache in a temporary home; they do not log in or contact AWS.
Java argument files keep child JVM launches independent of classpath command-line
length. White-box probes open selected packages **only
in the test JVM**; provider modules do not export their private implementation.
For local emulator conformance, add `-DpackagedEmulator -Pemulator-dynamo`
(or `emulator-cosmos` / `emulator-spanner`) and the existing emulator connection
properties. CI also consumes the deployed staging repository with a fresh Maven
cache, so reactor classes or previously installed artifacts cannot conceal
publication errors. These checks do not replace real-account authentication or
validation on each supported OS/architecture.

##### Known Spanner nested-value decoding issue

Spanner stores nested Map/List fields in STRING columns using the SDK's
`\u0001mcdb:json:` prefix followed by JSON. For example, `profile` containing
`{"name":"Alice"}` and `tags` containing `["vip","active"]` are encoded this way.
Point reads and queries restore these values as a Map and a List, respectively.
Change feeds currently parse the outer image JSON and apply field filtering,
but do not decode these field values: included `profile` and `tags` values
remain Strings containing the internal prefix and JSON.

This is a **known SDK portability issue**, not an accepted native-provider
constraint. The planned correction will consistently restore SDK-marked
Map/List values while preserving literal user strings, including strings
escaped because they resemble the marker. It will add point-read/query/feed
parity regressions for containers and literal strings. This correction is
not implemented yet.

The issue concerns the values and types of fields included in a payload.
It is separate from capture-mode/image availability and does not imply a
complete before- or post-image guarantee.

##### Spanner JSON Unicode compatibility

Spanner's internal Gson 2.15 reader uses strict parsing and rejects **unpaired
UTF-16 surrogates**, whether present as raw Java code units or JSON escapes such
as `\uD800` or `\uDC00`. These are malformed UTF-16, not ordinary Korean text,
valid emoji surrogate pairs, or a string-length limitation. Valid Unicode
continues to be supported. This does not add a common Map-input restriction or
change Cosmos/DynamoDB data paths, and does not establish that their services
preserve malformed Unicode.

**Existing data can be affected.** In point-read and query results, legacy
marked JSON STRINGs containing escaped lone surrogates now use the existing
parse-failure fallback: the entire raw marker-prefixed text (including the
leading U+0001 and `mcdb:json:` prefix) is returned instead of a Map/List or
other decoded value. Native JSON-column parse failures return the original JSON
text. Plain, unmarked STRING columns are not parsed by this reader; native
UTF-8 transport can still reject or replace malformed Java strings, so their
round-trip preservation is not guaranteed.

Other existing parse-failure policies remain in force:

- Invalid `FIELD_DATA` metadata disables field filtering on row reads, including
  the legacy null-column behavior; updates do not stamp replacement metadata.
  The JSON literal `null` is malformed metadata, not an empty field-name list.
  `[]` is a valid empty list; legacy null/numeric/boolean array-element coercion
  is retained. The JSON-null update fallback now preserves old fields instead
  of failing while merging a null list.
  Malformed-surrogate field-name metadata can trigger this no-filter/no-stamp
  fallback and expose columns previously excluded by metadata.
  Change-feed metadata failures strip `FIELD_DATA` but keep the other fields.
- Change-feed image JSON failures return `{"raw": originalImageJson}` regardless
  of column-type metadata. Key JSON failures use `malformed_envelope`.
  The [known nested-value decoding issue](#known-spanner-nested-value-decoding-issue)
  currently leaves marker STRINGs undecoded in change-feed images, so this is
  not a universal rejection of every event containing such stored text.

Inspect and correct affected stored values and metadata before upgrading; do not
assume all existing data is unaffected. Escaping a lone surrogate as `\uXXXX`
does not make it acceptable to the strict reader. Prefer valid Unicode at the
application boundary rather than relying on parser or transport replacement.

Both internal JSON readers explicitly retain a **1000-container nesting limit**,
rather than Gson's default 255. This counts from each parsed JSON root, separately
from the common write validator's 32 nested Map/List levels below the document
root. The metadata reader still requires a flat field-name array.
Native database limits remain separate: Spanner's native JSON-column nesting
limit does not apply to JSON encoded inside the SDK's marked STRING columns.

### Application-owned JSON processing

For common cursor persistence, this is **JSON to/from neutral values**, separate
from the optional POJO mapping above. Supply `Function<Object, String> serialize` and
`BiFunction<String, Class<?>, Object> deserialize`. The SDK requests only
`Object.class` (string-keyed Map, List, supported numbers, String, Boolean or
null). No POJO target is requested. The SDK validates the returned neutral
structures without copying their containers, then extracts immutable cursor state.
Do not modify returned Maps/Lists during the entire `fromToken` call. After it
returns, the cursor retains none of those containers and is unaffected by their
later modification. Validation is not a concurrent-mutation snapshot.

Numeric callback results must be exactly Byte, Short, Integer, Long, Float,
Double, BigInteger or BigDecimal. BigInteger/BigDecimal subclasses and other
Number implementations are rejected with the existing unsupported-neutral-value
`IllegalStateException`. This narrows the callback input contract: previously
accepted BigInteger/BigDecimal subclasses could override `toString()` and make
cursor text locale-dependent. Standard numeric formatting, scale/exponent text
and cursor wire behavior are unchanged; the read-side overflow profile below
still applies. Callbacks remain responsible for deterministic parsing and must
not locale-format values into strings.

Both functions must be thread-safe, deterministic, and must not mutate or retain
their arguments. Pass the corresponding function explicitly to each persistence
call; the cursor does not retain it, and there is no global registry or client
callback configuration. Every provider can use independent application functions.
Only persistence/restoration needs them; `now()`, `listCursors`, client
construction and in-memory cursor use need none.
Even persisting a `now()` sentinel explicitly requires the corresponding function.

The application selects and configures its JSON library. This example uses
Jackson 2.18.6 as an **application dependency** with the released compatibility
profile; it is not an SDK fallback or a promise about arbitrary mapper defaults.

Configure the mapper and callbacks once and reuse them across operations.
Complete all mapper configuration before first use; do not reconfigure a shared
mapper while it is in use.

```java
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.BiFunction;
import java.util.function.Function;

ObjectMapper json = new ObjectMapper(JsonFactory.builder()
        .streamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(1000).maxNumberLength(1000)
                .maxStringLength(20_000_000).maxNameLength(50_000).build())
        .build())
        .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .disable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .disable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
        .disable(DeserializationFeature.USE_LONG_FOR_INTS);
Function<Object, String> serialize = value -> {
    try {
        return json.writeValueAsString(value);
    } catch (IOException failure) {
        throw new UncheckedIOException(failure);
    }
};
BiFunction<String, Class<?>, Object> deserialize = (text, target) -> {
    if (target != Object.class) {
        throw new IllegalArgumentException("Unsupported JSON target.");
    }
    try (var parser = json.createParser(text)) {
        if (parser.nextToken() == null) return null;
        return json.readValue(parser, target);
    } catch (IOException failure) {
        throw new UncheckedIOException(failure);
    }
};
```

Use the initialized callbacks to persist and restore cursors:

```java
String saved = cursor.toToken(serialize);
ChangeFeedCursor resumed = ChangeFeedCursor.fromToken(saved, deserialize);
```

Keep this mapper separate from DTO-specific modules, coercions and polymorphic
typing. The compatibility profile has these deliberately specific behaviors:

- Object roots, arrays, scalars and null are supported. Integer tokens use
  Integer, Long, then BigInteger by range; floating tokens use Double (including
  overflow to infinity on read and negative zero). This does **not** relax finite
  Float/Double write validation or promise decimal fidelity across providers.
- Duplicate object keys keep the last value. One root is consumed; trailing
  content is ignored, and empty Object input produces null before cursor-shape checks.
  Comments, single quotes, unquoted names, leading-zero numbers, raw control
  characters and nonnumeric literals such as `NaN` are rejected. The SDK rejects
  a leading BOM, but permits one inside a string.
- Use the shown released parser constraints and its numeric-length accounting,
  not a total-token-character cap: decimal points, signs and exponent syntax
  do not all count like integer digits.
- Writers preserve keys, nulls, numeric values and string contents without type
  metadata. The SDK escapes isolated UTF-16 surrogates in cursor JSON before
  UTF-8/Base64URL encoding. Required JSON/wire encoding still occurs.

Signal **JSON processing failures** with `UncheckedIOException`. Cursor parse
failures become `CURSOR_EXPIRED/MALFORMED`.
Other callback exceptions, invalid result structures or a null serialized string
fail explicitly with `IllegalStateException` rather than being classified as
corrupted JSON. Runtime failures while accessing callback-returned containers or
values also use this sanitized contract-failure path, even if an accessor throws
`UncheckedIOException` or a cursor exception. Malformed retention fields remain
`CURSOR_EXPIRED/MALFORMED`; their values are not rendered into messages.
Diagnostics identify the serialize/deserialize stage and callback/access exception class, or a fixed
validation reason such as a null serializer result, unsupported neutral value,
non-string map key or cycle. Original callback messages, causes, suppressed
exceptions and payloads are omitted; keep application-side diagnostics if needed.

Spanner uses its own internal Gson reader/writer, independently of these cursor
functions. FIELD_DATA retains scalar lexical names (for example `2.00`, `1e+03`
and `-0`), and the marker and legacy corruption fallbacks remain, with the JSON-null field
metadata update correction described above:
invalid marked/native JSON can return raw text, invalid field metadata falls
back to legacy projection, and failed marked-container serialization retains the
logged textual fallback. These are storage compatibility rules, not a
universally portable JSON specification.

### create - Insert Only

`create()` inserts a new document. If a document with the same key already
exists, the operation **fails** with a conflict error. Use this when you need
insert-only semantics with duplicate detection.

```java
ResourceAddress addr = new ResourceAddress("mydb", "orders");
MulticloudDbKey key = MulticloudDbKey.of("customer-456", "order-123");
Map<String, Object> doc = Map.of("total", 99.95, "status", "pending");

client.create(addr, key, doc);   // Fails if document already exists
```

**Key behavior across providers:**

| Behavior | Cosmos DB | DynamoDB | Spanner |
|----------|-----------|----------|---------|
| Operation | `createItem()` | `putItem()` with `attribute_not_exists` condition | `newInsertBuilder` mutation |
| If exists | Throws CONFLICT | Throws CONFLICT | Throws CONFLICT |
| If not exists | Create | Create | Create |
| Return value | `OperationResponse<Void>` | `OperationResponse<Void>` | `OperationResponse<Void>` |

### read - Point Read

`read()` performs a single-document read using the full key. Returns a
non-null `OperationResponse<DocumentResult>`. Its `result()` contains a detached
mutable Map, or is null on absence; diagnostics then report `NOT_FOUND`.

```java
DocumentResult result = client.read(addr, MulticloudDbKey.of("customer-456", "order-123")).result();
if (result != null) {
    String status = (String) result.document().get("status");
}
```

**Key behavior across providers:**

| Behavior | Cosmos DB | DynamoDB | Spanner |
|----------|-----------|----------|---------|
| Operation | `readItem(id, partitionKey)` | `getItem(keyMap)` | `SELECT * WHERE partitionKey=@pk AND sortKey=@sk` |
| Not found | Null result, `NOT_FOUND` | Null result, `NOT_FOUND` | Null result, `NOT_FOUND` |
| Consistency | Session (default) | Eventual (default) | Strong |

Point reads are always efficient because the full key is provided. The provider
can go directly to the partition/item without scanning.

### update - Replace Existing

`update()` modifies an existing document. Cosmos and DynamoDB replace its body;
Spanner retains its existing partial-update transaction and FIELD_DATA merge.
If the document does **not** exist,
the operation **fails** with a not-found error. Use this when you need strict
update-only semantics.

```java
Map<String, Object> updated = Map.of("total", 109.95, "status", "shipped");

client.update(addr, MulticloudDbKey.of("customer-456", "order-123"), updated);   // Fails if not exists
```

**Key behavior across providers:**

| Behavior | Cosmos DB | DynamoDB | Spanner |
|----------|-----------|----------|---------|
| Operation | `replaceItem()` | `putItem()` with `attribute_exists` condition | `newUpdateBuilder` mutation |
| If exists | Replace | Replace | Update supplied fields |
| If not exists | Throws NOT_FOUND | Throws NOT_FOUND | Throws NOT_FOUND |
| Return value | `OperationResponse<Void>` | `OperationResponse<Void>` | `OperationResponse<Void>` |

### upsert - Create or Replace

`upsert()` creates a new document or **overwrites** an existing document with
the same key. It is an insert-or-update in all providers.

```java
ResourceAddress addr = new ResourceAddress("mydb", "orders");
MulticloudDbKey key = MulticloudDbKey.of("customer-456", "order-123");
Map<String, Object> doc = Map.of("total", 99.95, "status", "pending");

client.upsert(addr, key, doc);   // Creates or replaces the document
```

**Key behavior across providers:**

| Behavior | Cosmos DB | DynamoDB | Spanner |
|----------|-----------|----------|---------|
| Operation | `upsertItem()` | `putItem()` (no condition) | `insertOrUpdate` mutation |
| If exists | Replace | Replace | Replace |
| If not exists | Create | Create | Create |
| Return value | `OperationResponse<Void>` | `OperationResponse<Void>` | `OperationResponse<Void>` |

### delete - Idempotent Delete (silent on missing key)

`delete()` removes a document by key. If the document does not exist the
operation is a **silent no-op** — no exception is thrown. This is the LCD
across the supported providers: DynamoDB `DeleteItem` and Spanner
`Mutation.delete` are both idempotent natively, and the Cosmos provider
swallows the 404 to match. Callers can therefore retry deletes safely
without bespoke "ignore NOT_FOUND" handling.

```java
client.delete(addr, MulticloudDbKey.of("customer-456", "order-123"));
// Safe to call again — second invocation is also a no-op.
client.delete(addr, MulticloudDbKey.of("customer-456", "order-123"));
```

If you need to detect whether a key exists, use `read()` — it returns a
non-null response with `result() == null` and `diagnostics().outcome() == NOT_FOUND` when
the key does not exist, and does not mutate state. Check
`client.read(addr, key).result() != null`, not whether the response is non-null.
`update()` also throws `NOT_FOUND` on a missing key, but it
requires a document body and **overwrites the existing document on hit**,
so it is not a safe pure existence probe.

**Key behavior across providers:**

| Behavior | Cosmos DB | DynamoDB | Spanner |
|----------|-----------|----------|---------|
| Operation | `deleteItem(id, partitionKey)` | `deleteItem` (no condition) | `Mutation.delete(table, key)` |
| Not found | 404 swallowed (silent) | Silent (native) | Silent (native) |
| Return value | `OperationResponse<Void>` | `OperationResponse<Void>` | `OperationResponse<Void>` |


### Document Field Injection

When you call `create()`, `update()`, or `upsert()`, the SDK **injects key
fields into the document** automatically. You don't need to manually set `"id"`
or `"partitionKey"` in your JSON - the provider handles this:

```java
Map<String, Object> doc = Map.of("name", "Alpha Fund", "type", "EQUITY");

// No need to set "id" or "partitionKey" in doc - injected by provider
client.upsert(addr, MulticloudDbKey.of("acme", "port-1"), doc);
```

**What gets injected per provider:**

| Provider | Injected Fields | Source |
|----------|----------------|--------|
| **Cosmos DB** | `"id"` = key.sortKey() or key.partitionKey(), `"partitionKey"` = key.partitionKey() | Merged into document JSON before write |
| **DynamoDB** | `"partitionKey"` = key.partitionKey(), `"sortKey"` = key.sortKey() | Added as DynamoDB item attributes |
| **Spanner** | `"partitionKey"` = key.partitionKey(), `"sortKey"` = key.sortKey() or key.partitionKey() | Written as Spanner row columns |

> **Important**: The key is authoritative for each provider's key fields.
> Cosmos overwrites `"id"`/`"partitionKey"`; DynamoDB and Spanner write
> `"partitionKey"`/`"sortKey"`. This does not overwrite unrelated `"id"` fields
> on every provider. Injection occurs in native requests, not in the caller's Map.

---

## Query DSL

### Portable Expressions

The SDK provides a **portable query expression language** - write a WHERE-clause
filter once and it's automatically translated to each provider's native query
syntax (Cosmos SQL, DynamoDB PartiQL, Spanner GoogleSQL).

```java
QueryRequest query = QueryRequest.builder()
    .expression("status = @status AND priority > @minPriority")
    .parameter("status", "active")
    .parameter("minPriority", 3)
    .maxPageSize(25)
    .build();

QueryPage page = client.query(addr, query);
for (Map<String, Object> item : page.items()) {
    System.out.println(item);
}
```

This produces the following native queries:

| Provider | Generated Query |
|----------|----------------|
| **Cosmos DB** | `SELECT * FROM c WHERE (c.status = @status AND c.priority > @minPriority)` |
| **DynamoDB** | `SELECT * FROM "table" WHERE (status = ? AND priority > ?)` |
| **Spanner** | `SELECT * FROM table WHERE (status = @status AND priority > @minPriority)` |

### Parameter Binding

Parameters use `@name` syntax in expressions and are passed as a
`Map<String, Object>`:

```java
// Using .parameter() builder method (recommended)
QueryRequest query = QueryRequest.builder()
    .expression("portfolioId = @pid")
    .parameter("pid", "portfolio-alpha")
    .maxPageSize(50)
    .build();

// Using .parameters() with a pre-built map
QueryRequest query2 = QueryRequest.builder()
    .expression("sector = @sector AND marketValue > @minValue")
    .parameters(Map.of(
        "sector", "Technology",
        "minValue", 100000.0
    ))
    .maxPageSize(25)
    .build();
```

**Supported parameter types**: `String`, `Integer`, `Long`, `Double`, `Float`,
`Boolean`. Parameters are bound safely - no SQL injection risk.

### Portable Functions

Five functions are supported across all providers:

| Function | Syntax | Cosmos SQL | DynamoDB PartiQL | Spanner GoogleSQL |
|----------|--------|------------|-----------------|-------------------|
| **STARTS_WITH** | `STARTS_WITH(field, @val)` | `STARTSWITH(c.field, @val)` | `begins_with(field, ?)` | `STARTS_WITH(field, @val)` |
| **CONTAINS** | `CONTAINS(field, @val)` | `CONTAINS(c.field, @val)` | `contains(field, ?)` | `STRPOS(field, @val) > 0` |
| **FIELD_EXISTS** | `FIELD_EXISTS(field)` | `IS_DEFINED(c.field)` | `attribute_exists(field)` | `field IS NOT NULL` |
| **STRING_LENGTH** | `STRING_LENGTH(field) > @n` | `LENGTH(c.field) > @n` | `size(field) > ?` | `CHAR_LENGTH(field) > @n` |
| **COLLECTION_SIZE** | `COLLECTION_SIZE(field) > @n` | `ARRAY_LENGTH(c.field) > @n` | `size(field) > ?` | `ARRAY_LENGTH(field) > @n` |

#### Function Examples

```java
// Find portfolios whose name starts with "Alpha"
QueryRequest q1 = QueryRequest.builder()
    .expression("STARTS_WITH(name, @prefix)")
    .parameter("prefix", "Alpha")
    .build();

// Find positions containing "Tech" in the sector field
QueryRequest q2 = QueryRequest.builder()
    .expression("CONTAINS(sector, @term)")
    .parameter("term", "Tech")
    .build();

// Find documents that have a "metadata" field
QueryRequest q3 = QueryRequest.builder()
    .expression("FIELD_EXISTS(metadata)")
    .build();

// Find names longer than 20 characters
QueryRequest q4 = QueryRequest.builder()
    .expression("STRING_LENGTH(name) > @minLen")
    .parameter("minLen", 20)
    .build();
```

### Pagination (Continuation Tokens)

All queries support cursor-based pagination using continuation tokens. Request
a page, then pass the continuation token to get the next page:

```java
// First page
QueryRequest firstPage = QueryRequest.builder()
    .expression("status = @status")
    .parameter("status", "active")
    .maxPageSize(25)
    .build();

QueryPage page = client.query(addr, firstPage);
processItems(page.items());

// Subsequent pages
while (page.continuationToken() != null) {
    QueryRequest nextPage = QueryRequest.builder()
        .expression("status = @status")
        .parameter("status", "active")
        .maxPageSize(25)
        .continuationToken(page.continuationToken())
        .build();
    page = client.query(addr, nextPage);
    processItems(page.items());
}
```

Continuation tokens are **opaque strings** - their format differs by provider
(Cosmos uses its own JSON token, DynamoDB uses an encoded last-evaluated-key,
Spanner uses a numeric offset). Never parse or construct them manually.

### Full Scan (No Filter)

To retrieve all documents in a collection (a full scan), omit the expression:

```java
QueryRequest scanAll = QueryRequest.builder()
    .maxPageSize(100)
    .build();

QueryPage page = client.query(addr, scanAll);
```

> **Warning**: Full scans read every document in the collection. For large
> datasets, this is expensive (cross-partition in Cosmos, full table scan in
> DynamoDB and Spanner). Always prefer expression-based filtering when possible.

### Expression-Based Filtering

Filter documents using field comparisons, logical operators, and functions:

```java
// Simple equality
QueryRequest q1 = QueryRequest.builder()
    .expression("portfolioId = @pid")
    .parameter("pid", "portfolio-alpha")
    .build();

// Range query
QueryRequest q2 = QueryRequest.builder()
    .expression("marketValue BETWEEN @low AND @high")
    .parameter("low", 50000.0)
    .parameter("high", 200000.0)
    .build();

// Set membership
QueryRequest q3 = QueryRequest.builder()
    .expression("severity IN (@s1, @s2)")
    .parameter("s1", "HIGH")
    .parameter("s2", "CRITICAL")
    .build();

// Negation
QueryRequest q4 = QueryRequest.builder()
    .expression("NOT status = @excluded")
    .parameter("excluded", "CLOSED")
    .build();
```

### Multi-Condition Queries

Combine multiple conditions with `AND` and `OR`, using parentheses for grouping:

```java
// All active high-value tech positions
QueryRequest query = QueryRequest.builder()
    .expression(
        "portfolioId = @pid AND sector = @sector AND marketValue > @minValue"
    )
    .parameter("pid", "portfolio-alpha")
    .parameter("sector", "Technology")
    .parameter("minValue", 100000.0)
    .maxPageSize(50)
    .build();

// Complex boolean logic with grouping
QueryRequest complex = QueryRequest.builder()
    .expression(
        "(severity = @high OR severity = @critical) AND status = @open"
    )
    .parameter("high", "HIGH")
    .parameter("critical", "CRITICAL")
    .parameter("open", "OPEN")
    .build();
```

### Native Expression Passthrough

When you need provider-specific features not available in the portable DSL
(e.g., `LIKE`, `ORDER BY`, aggregate functions), bypass the portable layer
with `nativeExpression()`:

```java
// Cosmos DB - full SQL capability
QueryRequest cosmosQuery = QueryRequest.builder()
    .nativeExpression(
        "SELECT c.symbol, c.marketValue FROM c " +
        "WHERE c.portfolioId = @pid ORDER BY c.marketValue DESC"
    )
    .parameter("pid", "portfolio-alpha")
    .maxPageSize(10)
    .build();

// DynamoDB - PartiQL syntax
QueryRequest dynamoQuery = QueryRequest.builder()
    .nativeExpression(
        "SELECT * FROM \"acme-risk-db__positions\" " +
        "WHERE begins_with(symbol, 'AA')"
    )
    .maxPageSize(10)
    .build();

// Spanner - GoogleSQL syntax
QueryRequest spannerQuery = QueryRequest.builder()
    .nativeExpression(
        "SELECT * FROM positions WHERE STARTS_WITH(symbol, 'AA') " +
        "ORDER BY marketValue DESC LIMIT 10"
    )
    .build();
```

> **Warning**: `expression` and `nativeExpression` are **mutually exclusive** -
> setting both throws an error. Native expressions break portability: switching
> providers requires rewriting the query.

### Translation Pipeline

When you use a portable `expression`, the SDK processes it through a four-stage
pipeline before execution:

```
┌───────────────────────────────────────────────────────────────────┐
│  1. PARSE     ExpressionParser converts the string to a typed    │
│               AST (Abstract Syntax Tree)                         │
│                                                                  │
│  2. VALIDATE  ExpressionValidator checks that all @parameters    │
│               are bound and function signatures are correct      │
│                                                                  │
│  3. TRANSLATE Provider-specific ExpressionTranslator converts    │
│               the AST to native query syntax                     │
│                                                                  │
│  4. EXECUTE   Provider runs the translated query against the     │
│               database with bound parameters                     │
└───────────────────────────────────────────────────────────────────┘
```

This is fully transparent - your application code only provides the portable
expression string and parameters.

---

## Querying with Partition Keys

### Why Partition Keys Matter for Queries

In distributed databases, the **partition key determines where data lives
physically**. This has a direct impact on query performance:

- **Partition-scoped query**: When the query filter includes the partition key
  value, the database can go directly to the relevant partition. This is
  **O(partition size)**, not O(total data).
- **Cross-partition query (fan-out)**: When the partition key is not included
  in the filter, the database must scan **all partitions**. This is expensive
  and may not be supported in all providers.

#### Cosmos DB

Cosmos DB partitions data by the `/partitionKey` path. When a query includes
`partitionKey = @value`, Cosmos reads only that partition. Without it, the query
fans out across all partitions (requires the `cosmos.crossPartitionQuery`
feature flag).

#### DynamoDB

DynamoDB uses the hash key (`partitionKey`) as the partition key. Queries within
a partition (using the hash key) are efficient. Without it, a full table **Scan**
is required.

#### Spanner

Spanner distributes data across splits based on the primary key prefix. The
`(partitionKey, sortKey)` composite primary key provides locality for documents
sharing the same `partitionKey` prefix.

### Combining Expression Filters with Key Design

The most efficient queries combine **good key design** with **expression
filtering**. Example: positions within a portfolio.

#### Approach 1: Entity-per-partition + Full Scan + Client-Side Filter

```java
// Key: MulticloudDbKey.of(positionId, positionId) - each position in its own partition

// Query: fetch ALL positions, filter in Java
List<Map<String, Object>> allPositions = client.query(addr,
    QueryRequest.builder().maxPageSize(200).build()
).items();

List<Map<String, Object>> filtered = allPositions.stream()
    .filter(p -> "portfolio-alpha".equals(p.get("portfolioId")))
    .toList();
```

**Problem**: Reads every position document, performs a cross-partition scan,
then discards most results. O(N) where N = total positions across all
portfolios.

#### Approach 2: Entity-per-partition + Expression Filter (Better)

```java
// Key: MulticloudDbKey.of(positionId, positionId) - still entity-per-partition

// Query: let the database filter - only matching documents are returned
QueryRequest query = QueryRequest.builder()
    .expression("portfolioId = @pid")
    .parameter("pid", "portfolio-alpha")
    .maxPageSize(50)
    .build();

List<Map<String, Object>> positions = client.query(addr, query).items();
```

**Better**: The database applies the filter - you only receive matching
documents. But this is still a cross-partition scan (the database still reads
all partitions, it just doesn't return non-matching documents).

#### Approach 3: Partition-per-parent + Expression Filter (Best)

```java
// Key: MulticloudDbKey.of(portfolioId, positionId) - positions grouped by portfolio

// Query: the database knows to read only the "portfolio-alpha" partition
QueryRequest query = QueryRequest.builder()
    .expression("portfolioId = @pid")
    .parameter("pid", "portfolio-alpha")
    .maxPageSize(50)
    .build();

List<Map<String, Object>> positions = client.query(addr, query).items();
```

**Best**: By using `portfolioId` as the partition key (first argument to
`MulticloudDbKey.of`), the database can scope the query to a single partition. Combined with
the expression filter, this is a **single-partition read** - the most efficient
pattern possible.

> **Note on DynamoDB**: When documents use `MulticloudDbKey.of(portfolioId, positionId)`,
> `portfolioId` becomes the hash key (`"partitionKey"` attribute) and
> `positionId` becomes the sort key (`"sortKey"` attribute). This gives you
> efficient single-partition queries by `portfolioId` with range queries on
> `positionId` within each partition.

### Partition-Scoped Queries with `QueryRequest.partitionKey()`

The SDK provides a **portable partition-scoping mechanism** via
`QueryRequest.partitionKey()`. Instead of relying on the query expression to
include the partition key implicitly, you can set it explicitly on the query
request. Each provider maps this to its native partition-scoping mechanism:

| Provider | What `.partitionKey(value)` Does |
|----------|----------------------------------|
| **Cosmos DB** | Sets `CosmosQueryRequestOptions.setPartitionKey(new PartitionKey(value))` - query reads only that logical partition |
| **DynamoDB** | Adds a `partitionKey = :pk` equality condition to the scan filter - restricts results to items sharing the given hash key value |
| **Spanner** | Adds a `partitionKey = @pk` equality condition to the SQL WHERE clause |

#### Basic Usage

```java
// Scope query to a specific partition (e.g., a portfolio)
QueryRequest query = QueryRequest.builder()
    .expression("sector = @sector")
    .parameter("sector", "Technology")
    .partitionKey("portfolio-alpha")
    .maxPageSize(50)
    .build();

// Only returns positions within "portfolio-alpha" that match sector = Technology
QueryPage page = client.query(positionsAddr, query);
```

#### Full Scan Within a Partition

Omit the expression to retrieve all documents in a single partition:

```java
// Get ALL positions in portfolio-alpha (no expression filter)
QueryRequest allInPartition = QueryRequest.builder()
    .partitionKey("portfolio-alpha")
    .maxPageSize(100)
    .build();

QueryPage page = client.query(positionsAddr, allInPartition);
```

This is far more efficient than a full cross-partition scan - it reads only
the documents belonging to `"portfolio-alpha"`.

#### Cross-Partition Query (Default)

When `partitionKey` is not set (or set to `null`), the query fans out across
all partitions - the same behavior as before:

```java
// No partitionKey → cross-partition scan
QueryRequest crossPartition = QueryRequest.builder()
    .expression("severity = @sev")
    .parameter("sev", "CRITICAL")
    .maxPageSize(25)
    .build();
```

#### Combining with Native Expressions

`partitionKey()` works with both portable and native expressions:

```java
// Portable expression + partition scoping
QueryRequest portable = QueryRequest.builder()
    .expression("marketValue > @min")
    .parameter("min", 100000.0)
    .partitionKey("portfolio-alpha")
    .build();

// Native Cosmos SQL + partition scoping
QueryRequest native = QueryRequest.builder()
    .nativeExpression("SELECT c.symbol, c.marketValue FROM c ORDER BY c.marketValue DESC")
    .partitionKey("portfolio-alpha")
    .build();
```

#### Performance Impact

| Query Type | Cosmos DB | DynamoDB | Spanner |
|------------|-----------|----------|---------|
| With `.partitionKey()` | Single-partition read | Filtered by hash key | Filtered by partition key |
| Without `.partitionKey()` | Cross-partition fan-out | Full table scan | Full table scan |
| **Cost difference** | 1 partition vs. N partitions | 1 filter vs. full scan | 1 filter vs. full scan |

> **Best practice**: Always set `.partitionKey()` when you know the partition
> value at query time. This is especially important for Cosmos DB, where
> cross-partition queries consume significantly more RU/s.

---

## Multi-Tenant Architecture Patterns

The SDK supports multi-tenant architectures through the combination of
`ResourceAddress` database isolation and partition key design:

```
┌──────────────────────────────────────────────────┐
│               Risk Platform                       │
│                                                   │
│  ┌─────────────────────────────────────────────┐ │
│  │ TenantManager.addressFor("acme", "portfolios")│
│  │   → ResourceAddress("acme-risk-db", "portfolios") │
│  └────────────────────┬────────────────────────┘ │
│                       │                           │
│      ┌────────────────┼────────────────┐         │
│      ▼                ▼                ▼         │
│  ┌─────────┐   ┌───────────┐   ┌───────────┐   │
│  │ Cosmos   │   │ DynamoDB  │   │ Spanner   │   │
│  │ DB:      │   │ Table:     │   │ Table:    │   │
│  │ acme-    │   │ acme-      │   │ portfolios│   │
│  │ risk-db  │   │ risk-db__  │   │           │   │
│  │ /portfolios│ │ portfolios │   │           │   │
│  └─────────┘   └───────────┘   └───────────┘   │
└──────────────────────────────────────────────────┘
```

Each tenant's data is completely isolated at the storage level:
- **Cosmos DB**: Separate database per tenant
- **DynamoDB**: Separate tables per tenant (encoded as `tenantDb__collection`)
- **Spanner**: Shares a physical database, but collection names provide logical separation

---

## Error Handling

All provider exceptions are caught and wrapped in `MulticloudDbException` with a
portable error category:

```java
try {
    client.upsert(addr, key, doc);
} catch (MulticloudDbException e) {
    MulticloudDbErrorCategory cat = e.error().category();
    if (MulticloudDbErrorCategory.THROTTLED.equals(cat)) {
        retryWithBackoff();
    } else if (MulticloudDbErrorCategory.NOT_FOUND.equals(cat)) {
        createResource();
    } else if (MulticloudDbErrorCategory.CONFLICT.equals(cat)) {
        resolveConflict();
    } else if (MulticloudDbErrorCategory.AUTHENTICATION_FAILED.equals(cat)) {
        refreshCredentials();
    } else {
        log.error("Operation failed: provider={}, operation={}, category={}, status={}, retryable={}",
                e.error().provider(), e.error().operation(), cat,
                e.error().statusCode(), e.error().retryable());
    }
}
```

For native exceptions handled by the provider error mappers, the SDK already
preserves the native message in both `e.getMessage()` and `e.error().message()`,
and the original exception in `e.getCause()`. `getMessage()` alone does **not**
format every structured field. Inside the catch block, inspect the envelope and
optional diagnostics directly:

```java
MulticloudDbError error = e.error(); // provider, operation, category, statusCode, retryable
Map<String, String> details = error.providerDetails();
OperationDiagnostics diagnostics = e.diagnostics();
String requestId = diagnostics == null ? details.get("requestId") : diagnostics.requestId();
String nativeMessage = error.message();
Throwable nativeCause = e.getCause();
```

Available details vary: Cosmos exposes activity ID as `requestId`, `subStatusCode`
and `requestCharge`; DynamoDB exposes `requestId`, `errorCode` and `serviceName`;
Spanner exposes `grpcStatus` and `errorMessage`, with no request ID supplied by
the current mapper. Missing information is not synthesized, and these fields
do not estimate document bytes. Native messages, causes and provider details
can contain sensitive information: apply application redaction/access policy
before logging them or a full exception. Raw exception logging is not
automatically safe.

Common write-validation errors instead identify the violated rule, actual Java
type and allowed type/condition, or observed depth and maximum (root Map depth
zero). They do not include document values, field names/Map keys or input
`toString()` output. This is separate from the
[cursor JSON callback boundary](#application-owned-json-processing), which
sanitizes callback failures and does not retain the original callback exception
or message. No new logging facility or general-purpose sanitizer is introduced.

See [compatibility.md](compatibility.md) for the full error category mapping
table across all providers.

---

## Result Set Control

The SDK supports portable `limit` (Top N) and `orderBy` on providers that declare the respective capabilities. Both are **capability-gated**: callers should check provider capabilities before using them. Unsupported options are not guaranteed to be silently ignored; providers may fail fast with `UNSUPPORTED_CAPABILITY` (for example, DynamoDB when `orderBy` is specified). Also note that DynamoDB's `result_limit` support is **per-page**, not a global Top N across the full logical result set.

### Checking Capabilities

```java
CapabilitySet caps = client.capabilities();
boolean canLimit  = caps.isSupported(Capability.RESULT_LIMIT);
boolean canOrder  = caps.isSupported(Capability.ORDER_BY);
```

| Capability | Cosmos DB | DynamoDB | Spanner |
|------------|:---------:|:--------:|:-------:|
| `result_limit` (Top N) | ✓ (`SELECT TOP N`) | ✓ (per-page) | ✓ (`LIMIT`) |
| `order_by` | ✓ | ✗ | ✓ |

> **Note:** DynamoDB's `result_limit=true` caps the _current scan page_, not
> the total result set. Use continuation tokens to iterate all matching items.

### Limiting Results

```java
QueryRequest q = QueryRequest.builder()
        .expression("score >= @min")
        .parameter("min", 80)
        .limit(10)                        // top 10 results
        .build();

QueryPage page = client.query(address, q);
System.out.println("Got " + page.items().size() + " items");
```

### Ordering Results

```java
QueryRequest q = QueryRequest.builder()
        .expression("portfolioId = @pid")
        .parameter("pid", "portfolio-42")
        .orderBy("marketValue", SortDirection.DESC)   // sort descending
        .orderBy("symbol",      SortDirection.ASC)    // secondary sort
        .limit(20)
        .build();
```

`SortOrder` validates field names against `[A-Za-z_][A-Za-z0-9_.]*` at construction time, rejecting any character that could be used for injection.

### Combining with Native Expressions

Handling of `orderBy` and `limit` with `nativeExpression` is provider-specific. For Cosmos DB and Spanner native passthrough, these fields are ignored and the native query string is sent as provided. For DynamoDB `ExecuteStatement`, `limit` is still applied, and setting `orderBy` causes an error. Use provider-native syntax for ordering/limiting when you need exact control over native query execution:

```java
// Cosmos DB native - full SQL control
QueryRequest q = QueryRequest.builder()
        .nativeExpression(
            "SELECT TOP 10 c.symbol, c.marketValue FROM c " +
            "ORDER BY c.marketValue DESC")
        .build();
```

---

## Change Feeds

Change feeds let you read the **ordered stream of modifications** (`CREATE`,
`UPDATE`, `DELETE`) to a collection, so downstream systems can react to data
changes without polling the full collection. The SDK exposes a single portable
model that works the same across Cosmos DB, DynamoDB Streams, and Spanner
change streams.

### When to use change feeds

Use the change-feed API when you need to:

- Materialise a downstream view (search index, cache, analytics warehouse)
  from an authoritative store.
- Trigger workflows when documents change (notifications, audit pipelines,
  webhooks).
- Replicate a subset of data to another system.

Change feeds are **not** a replacement for `query()`. They surface change
events in commit order, not snapshot semantics; if you need a consistent
point-in-time read of a whole collection, use `query()`.

### The three primitives

| Type / Method | Purpose |
|---|---|
| `ChangeFeedCursor` | An opaque, immutable position in the stream. Persist via `cursor.toToken(serialize)` / `ChangeFeedCursor.fromToken(token, deserialize)`; the token wire format is intentionally opaque and may evolve across SDK versions. |
| `ChangeFeedCursor.now()` | A provider-agnostic sentinel meaning "the live tip at the time of the next read". The first `readChanges` call hydrates it. |
| `client.listCursors(address).result()` | Discovers the current set of provider-side partitions and returns one cursor per partition, each positioned at the live tip. Use this to seed a multi-threaded reader. On Cosmos this fetches the feed ranges and runs a one-item warmup query per range to capture a live-tip continuation, so the RU cost scales with the partition count; cache the cursors for the lifetime of your reader rather than calling `listCursors` per page. |
| `client.readChanges(address, cursor)` | Drains **one page** of events from `cursor` and returns a `ChangeFeedPage` carrying `events`, `nextCursor`, `hasMore`, and `terminal` flags. |
| `CursorExpiredException` | Thrown when the SDK detects that a cursor can no longer be honoured (provider trimmed events, client-side 24h age cap, malformed/wrong-provider/wrong-resource token). |

Cursors are **opaque to your application**. Persist them as the
`String` returned by `cursor.toToken(serialize)` and restore them with
`ChangeFeedCursor.fromToken(token, deserialize)` — do not introspect the token
structure.

Check capability before you call:

```java
CapabilitySet caps = client.capabilities();
if (!caps.isSupported(Capability.CHANGE_FEED)) {
    throw new IllegalStateException(
            "Provider " + client.providerId() + " does not support change feeds");
}
```

### Provider provisioning prerequisites

The SDK does **not** auto-provision change-stream infrastructure on
`provisionSchema()` — you must configure it once per collection so that
CREATE / UPDATE / DELETE distinctions are preserved.

| Provider | What you must provision | How |
|---|---|---|
| **Azure Cosmos DB** | Container created with an **All-Versions-and-Deletes (AVAD)** change-feed policy, on an account that supports it. | Configure container settings in Azure Portal / ARM / Bicep; with the Java SDK, attach `ChangeFeedPolicy.createAllVersionsAndDeletesPolicy(Duration)` to the `CosmosContainerProperties` you pass to `createContainerIfNotExists`. |
| **Amazon DynamoDB** | Table stream enabled with `StreamSpecification(NEW_AND_OLD_IMAGES)`. | Enable via `UpdateTable` API or table console. The 24-hour retention is fixed by the service. |
| **Google Cloud Spanner** | `CREATE CHANGE STREAM <name> FOR <table> OPTIONS (value_capture_type = 'NEW_ROW')` DDL applied to the database. | Run as part of your schema migration. The default stream name resolved by the SDK is `<collection>_changes`; override per collection with the `changeStream.<collection>` connection key. |

Without these, the first `listCursors` or `readChanges` call surfaces a
portable `UNSUPPORTED_CAPABILITY` (or `PROVIDER_ERROR` on unhandled
shapes) carrying a provider-specific `reason` discriminator:

| Provider | Error class | `providerDetails.reason` |
|---|---|---|
| Cosmos | `MulticloudDbException(UNSUPPORTED_CAPABILITY)` mapped from a Cosmos 400 BadRequest whose message mentions AVAD / `ChangeFeedPolicy`. | `avad_not_enabled` |
| DynamoDB | `MulticloudDbException(UNSUPPORTED_CAPABILITY)` (table stream not enabled, or `StreamSpecification` not `NEW_AND_OLD_IMAGES`). | `stream_not_enabled` |
| Spanner | `MulticloudDbException(UNSUPPORTED_CAPABILITY)` (referenced change stream missing or pointed at the wrong table). | `stream_not_enabled` |

All three normalise to the same portable category, so a single
`catch (MulticloudDbException e)` branch on
`e.error().category() == UNSUPPORTED_CAPABILITY` works across providers;
inspect `e.error().providerDetails().get("reason")` only if the call
site needs to surface the specific provisioning hint.

### Reading a change feed (single-thread)

```java
ResourceAddress address = new ResourceAddress("appdb", "orders");

// Start from the live tip (skip historical events).
ChangeFeedCursor cursor = ChangeFeedCursor.now();

while (true) {
    ChangeFeedPage page = client.readChanges(address, cursor);

    for (ChangeEvent ev : page.events()) {
        System.out.printf("%s %s commitTs=%s%n",
                ev.type(), ev.key(), ev.commitTimestamp());
        applyDownstream(ev);
    }

    cursor = page.nextCursor();
    persist(cursor.toToken(serialize)); // save after every successful batch

    if (!page.hasMore()) {
        // Caught up. Sleep briefly to avoid hot-spinning the provider.
        Thread.sleep(500);
    }
}
```

### Persisting cursors across restarts

Use the `serialize` and `deserialize` functions from
[application-owned JSON processing](#application-owned-json-processing).

`ChangeFeedCursor` is engineered so a single `String` is the complete state.
Persist `cursor.toToken(serialize)` after **every successful** batch — typically in the
same transaction as the downstream side-effect to guarantee at-least-once
delivery:

```java
String token = cursor.toToken(serialize);
saveTokenToDurableStore(workerId, token);

// On restart:
ChangeFeedCursor restored = ChangeFeedCursor.fromToken(
        loadTokenFromDurableStore(workerId), deserialize);
```

The token carries:

- The provider id (`cosmos` / `dynamo` / `spanner`).
- The resource binding (`database/collection`).
- The per-partition continuation positions.
- An issued-at timestamp, refreshed every time the SDK returns a `nextCursor`.

If a restored token's issued-at is more than **24 hours** in the past, the
SDK throws `CursorExpiredException` client-side without contacting the
provider — see the [recovery guidance](#recovering-from-an-expired-cursor)
below.

### Recovering from an expired cursor

`CursorExpiredException` is thrown on `readChanges` (or eagerly on
`ChangeFeedCursor.fromToken` for client-side issues) when the cursor cannot
be honoured. The reason is exposed in
`exception.error().providerDetails().get("reason")`:

| `reason` | Cause | Recovery |
|---|---|---|
| `TOKEN_AGED_OUT` | The cursor's issued-at is > 24 h old. | Mint a fresh `ChangeFeedCursor.now()` and accept the gap. |
| `PROVIDER_TRIMMED` | The provider trimmed events the cursor was about to read (Cosmos 410, Dynamo `TrimmedDataAccessException`, Spanner partition outside retention). | Re-bootstrap with `listCursors()` and accept the gap. |
| `ITERATOR_EXPIRED` | A persisted server-side iterator handle aged out before its next read (today: DynamoDB Streams' ~5-minute inactivity window on a persisted shard iterator). Events at that position may still exist but the bookmark is no longer addressable. | Re-bootstrap with `listCursors()` from the live tip; records produced between the expired iterator's position and the new live tip will be skipped. |
| `MALFORMED` / `VERSION_UNSUPPORTED` | Token isn't a valid SDK token, or was minted by a newer codec. | Reject the token and start fresh. |
| `PROVIDER_MISMATCH` / `RESOURCE_MISMATCH` | Token was minted against a different provider or `database/collection`. | Operator / configuration error — do not silently restart; alert. |

The portable recovery pattern is:

```java
try {
    page = client.readChanges(address, cursor);
} catch (CursorExpiredException e) {
    String reason = e.error().providerDetails().getOrDefault("reason", "");
    if ("PROVIDER_MISMATCH".equals(reason) || "RESOURCE_MISMATCH".equals(reason)) {
        throw e; // configuration bug — fail loud.
    }
    // Best-effort restart at the live tip; downstream will get a gap.
    LOG.warn("Cursor expired ({}). Restarting from live tip.", reason);
    cursor = ChangeFeedCursor.now();
    continue;
}
```

### Multi-threaded pattern (one worker per cursor)

For throughput, scale horizontally by dedicating **one worker thread per
cursor** returned by `listCursors`. Each worker drives its own cursor; the
SDK does not require coordination between workers.

A complete runnable worker-pool example will ship in a follow-up release. The
sketch:

```java
List<ChangeFeedCursor> cursors = client.listCursors(address).result();
ExecutorService pool = Executors.newFixedThreadPool(cursors.size());
for (ChangeFeedCursor seed : cursors) {
    pool.submit(() -> runWorker(client, address, seed));
}

// In runWorker:
ChangeFeedCursor cursor = restoredOr(seed);
while (!Thread.currentThread().isInterrupted()) {
    ChangeFeedPage page = client.readChanges(address, cursor);
    for (ChangeEvent ev : page.events()) apply(ev);
    cursor = page.nextCursor();
    persistPerWorker(workerId, cursor.toToken(serialize));
    if (!page.hasMore()) Thread.sleep(500);
}
```

Provider-side partition splits and merges are absorbed transparently by the
SDK: the next cursor's token carries the updated set of partitions, so the
worker continues without re-listing.

### Provider semantics & caveats

| Concern | Cosmos DB | DynamoDB | Spanner |
|---|---|---|---|
| Maximum history horizon | 24 h baseline; up to 30 d via opt-in (`ChangeFeedConfig.extendedRetention`) provisioning an AVAD `ChangeFeedPolicy` (Continuous Backup tier–capped) | **24 h fixed** (DynamoDB Streams is service-bounded) | 24 h baseline; up to 7 d via opt-in (`ChangeFeedConfig.extendedRetention`) emitted as `CREATE CHANGE STREAM ... OPTIONS(retention_period)` |
| `commitTimestamp` source | AVAD `metadata.crts`, falling back to `_ts` (second resolution) | `ApproximateCreationDateTime` (sub-second, approximate) | True commit timestamp (microsecond) |
| Emits `DELETE`? | Yes (AVAD policy required) | Yes (with `NEW_AND_OLD_IMAGES`) | Yes |
| CREATE vs UPDATE distinguishable? | Yes (via AVAD `metadata.operationType`) | Yes (via `OperationType`) | Yes (via `mod_type`) |
| Partition discovery cost | Cheap — `getFeedRanges()` is a metadata call | One `DescribeStream` per call | One bootstrap TVF call |

For applications that need history older than 24 h with cross-provider
portability, the default 24-hour baseline is the lowest common denominator
(DynamoDB Streams is service-bounded). To extend the floor on Cosmos and
Spanner — at the cost of losing parity with the Dynamo adapter — see
[Extending change-feed history beyond 24 hours](#extending-change-feed-history-beyond-24-hours)
below. The compatibility matrix in [compatibility.md](compatibility.md)
calls out the per-provider ceilings.

`commitTimestamp` is documented as "the provider's authoritative ordering
timestamp," not necessarily a true commit time. Use it for ordering and
checkpointing, not as a precise clock reading.

---

## Extending change-feed history beyond 24 hours

The portable change-feed read path ships with a 24-hour history floor on
every provider. To request a longer server-side retention window, opt in via
`ChangeFeedConfig.builder().extendedRetention(Duration)` on
`MulticloudDbClientConfig`:

```java
MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
        .provider(ProviderId.COSMOS)
        .connection("endpoint", "...")
        .changeFeed(ChangeFeedConfig.builder()
                .extendedRetention(Duration.ofDays(7))
                .build())
        .build();

try (MulticloudDbClient client = MulticloudDbClientFactory.create(config)) {
    client.ensureContainer(ResourceAddress.of("orders", "events"));
    // ...
}
```

### Fail-fast capability gate

At client-build time the SDK reads the provider's `CapabilitySet` and refuses
to construct the client when the requested provider does not declare
`Capability.EXTENDED_CHANGE_FEED_HISTORY`:

| Provider | `EXTENDED_CHANGE_FEED_HISTORY` |
|---|---|
| Cosmos DB | ✅ supported |
| Spanner | ✅ supported |
| DynamoDB | ❌ not supported (server-side stream retention is fixed at 24 h) |

When the capability is absent the SDK throws
`MulticloudDbException` with category `UNSUPPORTED_CAPABILITY` and
`providerDetails.reason="extended_retention_unavailable"` — the gate throws
before any change-feed-substrate I/O is issued, and the underlying provider
client (already constructed by `adapter.createClient(...)`) is `close()`-d on
the same path so no control-plane channels leak.

### How the opt-in is honoured

| Provider | `ensureContainer()` behaviour | Failure → portable mapping |
|---|---|---|
| Cosmos DB | Sets an AVAD `ChangeFeedPolicy` on the container properties carrying the requested retention. | If the account lacks Continuous Backup, returns `UNSUPPORTED_CAPABILITY` (`reason=continuous_backup_required`). |
| Spanner | Emits `CREATE CHANGE STREAM <table>_changes FOR <table> OPTIONS (value_capture_type = 'NEW_ROW', retention_period = '<value>')` after the table-create (`NEW_ROW` requests new non-key column values; the reader still applies FIELD_DATA filtering). If a stream of the same name already exists with a different retention, `ensureContainer()` reads back the active retention via `INFORMATION_SCHEMA.CHANGE_STREAM_OPTIONS` and refuses to silently honour the mismatch — it throws `UNSUPPORTED_CAPABILITY` (`reason=extended_retention_not_enacted`, with both `requestedRetention` and `activeRetention` in `providerDetails`) so the divergence is loud rather than a silent retention drop. The stream name matches the reader's default convention so `listCursors()` / `readChanges()` transparently pick it up. | If the requested retention exceeds the database's native maximum, returns `UNSUPPORTED_CAPABILITY` (`reason=retention_exceeds_native_max`). |

`ChangeFeedConfig` defaults (`ChangeFeedConfig.defaults()`) leave behaviour
**bit-for-bit identical to v1** — the opt-in surface is purely additive.

### Cost callout — read before opting in

Extending the change-feed history window changes the bill differently on each
provider; the windows are **not interchangeable**. Plan the request against
the price driver that actually moves on your provider:

- **Cosmos DB** — extended retention requires Continuous Backup. The
  Continuous-Backup tiers (7-day and 30-day) are billed monthly per
  *provisioned-storage GB* — flat-rate by tier, not by change-volume.
  Verify your account is on the tier that covers the requested window before
  opting in.
- **Spanner** — change-stream retention beyond the default 7 days requires a
  database explicitly configured for extended retention. Cost scales with
  **change-data volume × retention** (writes that hit columns covered by the
  stream are billed for the full retention window). Wide tables with
  high-cardinality updates can produce a much larger bill at 30-day retention
  than at 1-day retention.
- **DynamoDB** — not applicable; server-side stream retention is fixed at
  24 h. For >24 h history with Dynamo today, drain the stream into a
  customer-provisioned Kafka cluster (outside the SDK).

The portable 24-hour baseline incurs no extra cost on any provider.

> **Roadmap — DynamoDB Kafka path:** A v1.x item will close the Dynamo
> capability gap by archiving DynamoDB Streams into a customer-provisioned
> Kafka cluster. Once shipped, callers will opt in to
> `ChangeFeedConfig.extendedRetention(...)` against Dynamo by additionally
> wiring Kafka broker configuration on `MulticloudDbClientConfig` — the
> consumer-facing `listCursors()` / `readChanges()` surface stays unchanged,
> so the only adapter-specific delta is the broker config at client-build
> time.

---
## Document TTL (Time-to-Live)

Set a per-document expiry at write time using `OperationOptions.ttlSeconds()`. Supported on `create()`, `upsert()`, and `update()`.

### Prerequisite: Enable Container-Level TTL

TTL is enforced at the provider level and requires the collection to be configured with TTL support before writing TTL-bearing documents.

| Provider | Required Setup |
|----------|----------------|
| Cosmos DB | Enable "Default Time to Live" on the container (set to `-1` for item-level control) |
| DynamoDB | Enable TTL on the table specifying `ttlExpiry` as the TTL attribute |
| Spanner | No native row-level TTL - `ROW_LEVEL_TTL=false`; `ttlSeconds` is silently ignored |

### Writing with TTL

```java
OperationOptions opts = OperationOptions.builder()
        .ttlSeconds(3_600)          // expire in 1 hour
        .build();

// TTL on create
client.create(address, key, doc, opts);

// TTL on upsert (create-or-replace)
client.upsert(address, key, doc, opts);

// TTL on update - carries TTL forward through the full-replace write
client.update(address, key, updatedDoc, opts);
```

### Checking TTL Support

```java
if (client.capabilities().isSupported(Capability.ROW_LEVEL_TTL)) {
    client.create(address, key, doc, OperationOptions.builder()
            .ttlSeconds(86_400)
            .build());
} else {
    // Provider will ignore ttlSeconds; write without TTL
    client.create(address, key, doc);
}
```

> **Important:** If you omit `ttlSeconds` on an `update()` call, the previously
> stored TTL attribute will be overwritten with no TTL (documents become
> permanent). Always pass the same `OperationOptions` on every write if you
> want TTL to persist.

---

## Document Metadata

Read write-metadata (last-modified timestamp, TTL expiry, version/ETag) by setting `includeMetadata(true)` on read operations. Metadata is **null by default** to avoid unnecessary overhead.

### Reading Metadata

```java
OperationOptions opts = OperationOptions.builder()
        .includeMetadata(true)
        .build();

DocumentResult result = client.read(address, key, opts).result();
DocumentMetadata meta = result.metadata();

if (meta != null) {
    System.out.println("Last modified : " + meta.lastModified());
    System.out.println("Expires at    : " + meta.ttlExpiry());    // null if no TTL
    System.out.println("Version/ETag  : " + meta.version());
}
```

### Provider Metadata Availability

| Field | Cosmos DB | DynamoDB | Spanner |
|-------|:---------:|:--------:|:-------:|
| `lastModified` | ✓ (from `_ts`) | ✗ | ✗ |
| `ttlExpiry` | ✗ | ✓ (stored attribute) | ✗ |
| `version` | ✓ (ETag) | ✗ | ✗ |

Fields the provider cannot supply are returned as `null`. Use
`Capability.WRITE_TIMESTAMP` to check before accessing `metadata()`.

```java
if (client.capabilities().isSupported(Capability.WRITE_TIMESTAMP)) {
    DocumentResult r = client.read(address, key,
            OperationOptions.builder().includeMetadata(true).build()).result();
    System.out.println(r.metadata().lastModified());
}
```

### System Property Stripping

Point-read projection retains each provider's existing behavior; neutral Maps
do not guarantee identical field visibility:

| Provider | Point-read payload |
|---|---|
| Cosmos | Removes root `_ts`, `_etag`, `_rid`, `_self`, `_attachments`, `id` and `partitionKey`. Nested fields with those names remain; `ttl` is not in this filter. |
| DynamoDB | Retains mapped native attributes, including `partitionKey`, `sortKey` and `ttlExpiry` when present. |
| Spanner | Omits internal `data`/`FIELD_DATA`; valid metadata selects document fields while retaining non-null key columns. Missing/malformed metadata uses legacy no-filter behavior, including null columns. |

Cosmos query rows and change-feed bodies do not use its point-read filter.
Do not infer feed completeness or cross-provider equality from the payload type.

---

## Document Size Enforcement

The former **399 KiB logical JSON estimate is no longer enforced**. It could not
reliably predict native storage size: keys/TTL, metadata, native encoding and
existing data all affect that size. No common input-Map byte estimate is used
to predict native acceptance.

The SDK adds no payload-size checks or size-warning logger. Size estimation and
cross-provider size advisories are deferred; structural validation remains.

Native SDKs/services decide size acceptance. DynamoDB has a
[400 KiB item limit](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/Constraints.html#limits-items),
Cosmos DB has a [2 MB item limit](https://learn.microsoft.com/en-us/azure/cosmos-db/concepts-limits#per-item-limits),
and Spanner applies [column, row and mutation/commit limits](https://cloud.google.com/spanner/quotas).
These measure different representations, not a common input-Map byte count.
The same input can therefore succeed on one provider and fail on another.
Spanner's partial `update()` preserves untouched columns and merges field
metadata, so its final stored/commit size cannot be determined from the supplied
fields alone. Cosmos and DynamoDB `update()` currently replace the document.

Native failures continue through the existing provider error normalization.
For example, Cosmos HTTP 413 maps to non-retryable `INVALID_REQUEST`
wherever it reaches the common Cosmos error mapper, with its native status,
message, cause, provider details and diagnostics preserved. DynamoDB
`ValidationException` maps to non-retryable `INVALID_REQUEST`; Spanner `INVALID_ARGUMENT` maps to
`INVALID_REQUEST` with native retryability. Do not treat every provider quota
error as a size error, or every `INVALID_REQUEST` as a size failure. Native
validation may occur after network I/O and incur cost. Inspect the normalized
category/status and documented provider constraints; do not blindly retry an
unchanged oversized request. No automatic chunking, offload or bypass option is
provided.

Cosmos HTTP 413 previously mapped to `PROVIDER_ERROR`. Update category-based
switches, metrics and custom retry policies to account for `INVALID_REQUEST`;
the native status remains 413 and `retryable` remains false.

### Exact input validation and nesting

`create()`, `update()` and `upsert()` still reject null roots, unsupported neutral
values, non-string keys, non-finite floating values, cycles and excessive depth
with non-retryable `INVALID_REQUEST` before provider delegation. Closed-client
validation remains first. Input validation is not a guarantee of native success.

The common depth limit is **32 nested Map/List levels below the document root**:
the root Map is depth **0**, each Map or List value adds one level, empty
containers count, and scalar values add none. The longest path determines depth;
shared acyclic subtrees are allowed. Depth 32 is accepted and depth 33 rejected.
For example, `{"field": []}` has depth 1, while `{"field": [{"child": {}}]}`
has depth 3.

This uses [DynamoDB's 32-level document limit](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/HowItWorks.NamingRulesDataTypes.html#HowItWorks.DataTypes.Document)
as the lowest common denominator; Cosmos permits 128 embedded object/array
levels. DynamoDB's root item attribute map is not an extra nested `M`; each
nested Map/List maps to one `M`/`L`. Their wire wrappers and added root scalar
keys/TTL do not add document levels. Spanner maps root fields to columns and
nested Map/List fields to marker-prefixed JSON STRINGs, not native JSON columns.
The limit applies to submitted update fields, not untouched legacy data.
It does not change cursor validation or provider read/query/feed parser limits.

---

## Provider Diagnostics

Point writes, point reads, cursor discovery and management calls return
`OperationResponse<T>` with `result()` and `diagnostics()`. Query and change-feed
calls retain `QueryPage` and `ChangeFeedPage`, each with the same
`OperationDiagnostics` type. Database failures still throw
`MulticloudDbException`; its diagnostics preserve the typed error and available
native metadata. Existing ordinary Java validation exceptions are not converted
just to attach diagnostics.

### Point Diagnostics

```java
OperationResponse<DocumentResult> response = client.read(address, key);
OperationDiagnostics diag = response.diagnostics();
if (diag.outcome() == OperationOutcome.NOT_FOUND) {
    // The response and diagnostics still exist; response.result() is null.
} else {
    Map<String, Object> document = response.result().document();
}

System.out.println(diag.startTime());
System.out.println(diag.endTime());
System.out.println(diag.duration());
ResourceConsumption consumption = diag.consumption();
if (consumption != null) {
    System.out.printf("%s %s (coverage=%s)%n",
            consumption.amount(), consumption.unit(), consumption.coverage());
}
```

Times describe the public wrapper call, including native retries and result
materialization, not an individual service request. `duration()` uses a
monotonic clock; wall-clock start/end may move backward after a clock adjustment.
The outcome is independent of native status: a Cosmos read miss can have
HTTP 404 with `NOT_FOUND`, a Dynamo read miss HTTP 200 with `NOT_FOUND`, and an
idempotent Cosmos delete HTTP 404 with `SUCCESS`.

Consumption is observed RU or capacity, **not currency**. Null means unavailable;
a present zero is a measured zero. `coverage()` is `UNKNOWN` for current point/page
mappings: the returned amount is not a guaranteed total across hidden retries
or internal requests. Do not combine different units. Legacy `requestCharge()`
still uses zero for both unavailable and measured zero; old builder calls do
not automatically populate the new consumption field.

If native RU or capacity is negative, NaN, or infinite, Cosmos and Dynamo adapters
log a warning and leave the entire `consumption()` object null. Successful database
work and original database errors are preserved, along with other diagnostics.
Legacy `requestCharge()` uses its unavailable sentinel of zero for these invalid
measurements, not a measured zero. Direct `ResourceConsumption` construction still
rejects invalid amounts.

`OperationDiagnostics.toString()` includes start/end times, duration, outcome,
status code/domain and consumption amount/unit/coverage alongside legacy fields.
Unavailable consumption prints as `consumption=null`, distinct from a measured
zero. Session tokens remain masked as `<present>`; request IDs and ETags are still
included, so review sensitivity before logging. This is diagnostic text, not a
stable serialization format.

### Query Diagnostics

```java
QueryRequest q = QueryRequest.builder()
        .expression("status = @s")
        .parameter("s", "active")
        .build();

QueryPage page = client.query(address, q);

OperationDiagnostics diag = page.diagnostics(); // non-null on SDK-completed pages
System.out.printf("Provider  : %s%n", diag.provider().id());
System.out.printf("Operation : %s%n", diag.operation());
System.out.printf("Latency   : %s ms%n", diag.duration().toMillis());
System.out.printf("Item count: %d%n", diag.itemCount());
if (diag.requestId() != null) {
    // Use according to the application's correlation-ID logging policy.
    System.out.printf("Request ID: %s%n", diag.requestId());
}
if (diag.statusCode() != null) {
    System.out.printf("Status: %s %d%n", diag.statusCodeDomain(), diag.statusCode());
}
if (diag.consumption() != null) {
    ResourceConsumption usage = diag.consumption();
    System.out.printf("Usage: %s %s (%s)%n", usage.amount(), usage.unit(), usage.coverage());
}
```

Manually constructed legacy pages/diagnostics can still have absent diagnostics
or timing fields. Only results completed by the public client are guaranteed
to have the common summary.

Change-feed pages use the same access pattern:

```java
// Use a previously acquired cursor on a provider with CHANGE_FEED support.
ChangeFeedPage page = client.readChanges(address, cursor);
OperationDiagnostics diag = page.diagnostics();
System.out.printf("Outcome: %s, events: %d%n", diag.outcome(), diag.itemCount());
cursor = page.nextCursor(); // Preserve the cursor separately from diagnostics.
```

### Populated Fields by Operation

| Path | Cosmos DB | DynamoDB | Spanner |
|---|---|---|---|
| Common summary | Start/end, monotonic duration, outcome, provider/operation | Same | Same |
| Point native metadata | HTTP status/Activity ID, ETag/session token, RU when returned | HTTP status/request ID, capacity when returned | No synthesized success status, ID, ETag or consumption |
| Typed provider failure | Available HTTP status/ID and RU | Available HTTP status/ID; consumption generally unavailable | Available gRPC error code; consumption unavailable |
| Query page | Activity/correlation ID, session token/response ETag, typed RU when returned, item count; native success status unavailable | HTTP/request ID, typed capacity when returned (Query/Scan and both PartiQL routes), item count | Wrapper summary/item count only |
| Feed page | Observed page ID/tokens/RU and event count; native success status unavailable | GetRecords HTTP/request ID and event count; no capacity value | Wrapper summary/event count only |
| Cursor/management | Wrapper summary only; no native aggregation | Same; ensureDatabase is a local no-op | Same |

Use `statusCodeDomain()` with `statusCode()`: HTTP and gRPC numbers are different
domains. `requestId()` is a provider identifier, not a wrapper/trace ID or a list
of attempts. Cosmos pages prefer Activity ID and fall back to the native
correlated activity ID when supplied. The pinned Cosmos `FeedResponse` exposes
no public HTTP status, so successful query/feed pages do not invent HTTP 200
or 304. A page ETag is native page metadata, not an individual document's ETag.
DynamoDB prefers response metadata IDs, then HTTP headers; blank/`UNKNOWN`
sentinels remain unavailable. Both PartiQL routes now request
`ReturnConsumedCapacity.TOTAL`, matching Query/Scan and point operations.
Empty native pages still retain their observations. When no native data page
is produced (including local/terminal or cursor-hydration-only paths), only
the common summary is guaranteed. Feed observations do not aggregate cursor
discovery, shard-transition requests or hidden retries. Specialized native
cursor-expiry and provisioning errors retain their available native diagnostics
without changing their exception subtype/category. No additional requests,
profile execution or polling are introduced to populate diagnostics.

### Native Diagnostics Logging

`MulticloudDbClientConfig.builder().nativeDiagnosticsEnabled(true)` enables
available native details for Cosmos point/query and DynamoDB point/query
responses, subject to application log levels. Cosmos point responses below
the slow-operation thresholds now honor this opt-in at INFO; responses already
logged at WARN do not duplicate their native details at INFO. The default
remains disabled, and existing slow-operation/error logging is unchanged.

This is not a universal per-call native trace: Spanner exposes no comparable
native diagnostics object, and the option does not enable native logging on
change-feed, cursor-discovery or management calls. It does not expose native
strings or SDK objects through `OperationDiagnostics`. See
[configuration and logging boundaries](configuration.md#native-diagnostics-logging)
before enabling potentially sensitive, expensive native output.

### Response Migration

This is a **source/binary return-type change**: recompile applications and
external provider implementations. Ignoring a write's new return value often
still compiles, but its JVM descriptor has changed. Unwrap read/cursor results
with `.result()`; check read absence using `outcome()` or the null result, never
by testing whether the response itself is null. Public management calls now
return `OperationResponse<Void>` while their behavior is unchanged. Query/feed
page types and document ownership remain unchanged.

`duration()` now consistently measures public-wrapper elapsed time rather than
the previous adapter-only query interval, and `operation()` names the public
method. Existing native metadata getters remain; new diagnostics extensions
are additive. SPI point calls return carriers whose metadata is finalized at
the public wrapper; management/cursor SPI contracts remain unchanged.

### Estimating Cost from Diagnostics

Diagnostics report **observed resource usage, not a bill**. Applications can
apply a matching price to that usage for a limited estimate; the SDK does not
fetch prices, identify billing modes or calculate charges.

| Billing model | How diagnostics help | What else is needed |
|---|---|---|
| Cosmos DB serverless | Sum observed `COSMOS_REQUEST_UNIT` amounts, divide by 1,000,000 and multiply by the applicable price per million RU | Account/region/currency-specific serverless price; other bill components are separate |
| Cosmos DB manual/autoscale provisioned throughput | Measure workload RU demand and compare query/operation efficiency | Provisioned/autoscaled RU/s and applicable hourly billing rules; consumed RU is not provisioned RU/s |
| DynamoDB on-demand | Sum observed read and write capacity separately, then apply the corresponding read/write request-unit prices | Verified request/meter classification, region, table class and applicable pricing; the common unit does not distinguish reads from writes |
| DynamoDB provisioned capacity | Measure usage to inform capacity planning | Provisioned read/write capacity over time and its hourly prices; observed consumption is not reserved capacity |
| Spanner | Compare operation latency and workload volume, not per-request monetary cost | Cloud Billing and deployment/storage/network information; `consumption()` is unavailable |

Before estimating:

1. Group observations by resource/account, region, billing mode, currency and
   price period. Keep Cosmos RU and Dynamo capacity separate. For Dynamo,
   separate read/write meters using the known native workload, not only
   `operation()`: a public query may contain native PartiQL. Do not apply one
   price to a mixed read/write batch or invent an index/replication breakdown.
2. Collect each returned page or point diagnostic once, plus available typed
   failure diagnostics. Do not multiply an observed amount by `itemCount()` or
   apply item-size/consistency factors again: the native observation already
   reflects the work it covers. Do not retry operations just to obtain a price.
3. Count missing consumption separately from observed zero. Current
   `coverage()` is `UNKNOWN`: hidden requests/retries, cursor hydration and
   shard transitions are not guaranteed to be included. Do not add guessed
   retries or call the result a complete total or guaranteed lower bound.
4. Supply the applicable published or contracted rate yourself, and reconcile
   against provider usage/billing reports. Storage, backup, replication, data
   transfer, other services, discounts, free allowances and taxes can change
   the final charge; they are not priced by this example.

**Keep the estimation interface portable; keep pricing policy application-owned.**
The SDK supplies observations. The application supplies resource/account, region,
billing mode, currency, price period and, for DynamoDB, the native read/write
classification. These cannot all be inferred from `OperationDiagnostics`.
Use an application-owned properties file, configuration service or another
trusted configuration source; the SDK does not read pricing configuration.

The following is an **application example, not new SDK types or configuration
keys**. Each named profile represents a billing group and meter. Replace the
invented rates with applicable published/contracted prices; all three rates
below are arithmetic examples, not current provider prices.

```properties
# The application associates each profile with its resource, region and price period.
orders.provider=cosmos
orders.meter=COSMOS_SERVERLESS_RU
orders.currency=USD
orders.pricePerMillion=1.00

catalogReads.provider=dynamo
catalogReads.meter=DYNAMO_ON_DEMAND_READ
catalogReads.currency=USD
catalogReads.pricePerMillion=1.00

catalogWrites.provider=dynamo
catalogWrites.meter=DYNAMO_ON_DEMAND_WRITE
catalogWrites.currency=USD
catalogWrites.pricePerMillion=1.00

# Use EXTERNAL_BILLING for Spanner or provisioned Cosmos/Dynamo workloads.
ledger.provider=spanner
ledger.meter=EXTERNAL_BILLING
ledger.currency=USD
```

For DynamoDB, select the read or write profile from the known native request
semantics, not simply the public method name. The common capacity unit cannot
detect a wrong read/write profile. Split mixed workloads before estimating.
Only choose the usage-priced profiles when the resource actually uses the
specified billing model; a Cosmos RU observation alone does not prove serverless.

This Java 17 helper uses the same estimation method for every profile. It returns
an explicit status, currency, coverage and explanation. An unavailable estimate
has a null amount, never a fabricated zero. Missing/invalid configuration fails
explicitly rather than silently selecting a default price.

```java
import com.multiclouddb.api.*;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Properties;

class ApplicationCostEstimator {
    enum Meter {
        COSMOS_SERVERLESS_RU, DYNAMO_ON_DEMAND_READ,
        DYNAMO_ON_DEMAND_WRITE, EXTERNAL_BILLING
    }
    enum Status { ESTIMATED, UNAVAILABLE }

    record PricingPolicy(ProviderId provider, Meter meter, Currency currency,
                         BigDecimal pricePerMillion) {
        PricingPolicy {
            java.util.Objects.requireNonNull(provider);
            java.util.Objects.requireNonNull(meter);
            java.util.Objects.requireNonNull(currency);
            if (meter != Meter.EXTERNAL_BILLING) {
                ProviderId expected = meter == Meter.COSMOS_SERVERLESS_RU
                        ? ProviderId.COSMOS : ProviderId.DYNAMO;
                if (!expected.equals(provider)) {
                    throw new IllegalArgumentException("Provider does not match pricing meter");
                }
                if (pricePerMillion == null || pricePerMillion.signum() < 0) {
                    throw new IllegalArgumentException("A non-negative price is required");
                }
            }
        }
    }
    record CostEstimate(Status status, BigDecimal amount, Currency currency,
                        ResourceConsumption.Coverage coverage, String note) {}

    static PricingPolicy loadPolicy(Properties properties, String profile) {
        String prefix = profile + ".";
        Meter meter = Meter.valueOf(required(properties, prefix + "meter"));
        return new PricingPolicy(
                ProviderId.fromId(required(properties, prefix + "provider")),
                meter, Currency.getInstance(required(properties, prefix + "currency")),
                meter == Meter.EXTERNAL_BILLING ? null
                        : new BigDecimal(required(properties, prefix + "pricePerMillion")));
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing pricing property: " + key);
        }
        return value.trim();
    }

    static CostEstimate estimate(OperationDiagnostics d, PricingPolicy policy) {
        if (!policy.provider().equals(d.provider())) {
            throw new IllegalArgumentException("Diagnostics do not match pricing profile");
        }
        ResourceConsumption usage = d.consumption();
        if (policy.meter() == Meter.EXTERNAL_BILLING) {
            return new CostEstimate(Status.UNAVAILABLE, null, policy.currency(),
                    usage == null ? null : usage.coverage(),
                    "Requires capacity/deployment and billing data outside diagnostics");
        }
        if (usage == null) {
            return new CostEstimate(Status.UNAVAILABLE, null, policy.currency(), null,
                    "Provider consumption was not available");
        }
        ResourceConsumption.Unit expected = policy.meter() == Meter.COSMOS_SERVERLESS_RU
                ? ResourceConsumption.Unit.COSMOS_REQUEST_UNIT
                : ResourceConsumption.Unit.DYNAMODB_CAPACITY_UNIT;
        if (usage.unit() != expected) {
            throw new IllegalArgumentException("Consumption unit does not match pricing profile");
        }
        BigDecimal amount = BigDecimal.valueOf(usage.amount()).movePointLeft(6)
                .multiply(policy.pricePerMillion());
        return new CostEstimate(Status.ESTIMATED, amount, policy.currency(), usage.coverage(),
                "Observed usage only; not a complete bill or guaranteed retry-inclusive total");
    }
}
```

Load configuration once at application startup, then reuse the selected policy.
The call site below is unchanged across providers; `billingProfile` is selected
by the application for the resource and request meter. Use the same approach
with query/feed page diagnostics or available typed-failure diagnostics.

```java
Properties prices = new Properties();
try (var reader = java.nio.file.Files.newBufferedReader(
        java.nio.file.Path.of("pricing.properties"))) {
    prices.load(reader); // Let configuration/I/O errors fail startup.
}
var policy = ApplicationCostEstimator.loadPolicy(prices, billingProfile);

OperationDiagnostics d = response.diagnostics();
var estimate = ApplicationCostEstimator.estimate(d, policy);
if (estimate.status() == ApplicationCostEstimator.Status.ESTIMATED) {
    System.out.printf("Observed usage estimate: %s %s; coverage=%s; %s%n",
            estimate.amount().toPlainString(), estimate.currency().getCurrencyCode(),
            estimate.coverage(), estimate.note());
} else {
    System.out.println("Estimate unavailable: " + estimate.note());
}
```

With the **invented** rate of 1.00 per million units, 2,000,000 observed units
produce an estimate of 2.00 in the configured currency. No rounding to cents
is applied per call, so small estimates are not lost before aggregation.
Sum estimates only within matching billing groups/currencies and track
`UNAVAILABLE` counts and non-complete coverage separately. No observations, or
only unavailable observations, is not evidence of a zero-cost workload.
Even `COMPLETE` usage coverage would not include all other bill components.

This makes the **application interface portable, not the underlying billing
models equivalent**. Do not use `requestCharge()` to check availability. Streams
consumption cannot be priced from this API, and provisioned/Spanner estimation
would need a separate application policy with external billing inputs, not a
latency-to-price conversion or a guessed per-request cost.

For a forecast, measure a representative workload mix, estimate average observed
units per logical operation including its pages, and multiply by the planned
operation volume before applying prices. Report sample size, missing observations
and coverage limitations. Changing document sizes, query selectivity, indexes
or consistency can invalidate the sample. For provisioned modes, use workload
measurements to size capacity rather than treating this usage calculation as
the monthly bill.

Consult current provider documentation rather than embedding fixed rates:
[Cosmos provisioned versus serverless](https://learn.microsoft.com/en-us/azure/cosmos-db/throughput-serverless),
[Cosmos billing](https://learn.microsoft.com/en-us/azure/cosmos-db/understand-your-bill),
[DynamoDB on-demand units](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/on-demand-capacity-mode.html)
and [DynamoDB pricing](https://aws.amazon.com/dynamodb/pricing/).
For Spanner, use the billing guidance below; latency is not a price multiplier.

### Checking Spanner Billing

Spanner does not return a per-call RU-equivalent charge. Execution time,
CPU statistics, mutation counts and provisioned Processing Units are not a
request's monetary cost. **PROFILE is not needed to view billing**, and this
SDK does not enable it or collect commit statistics for diagnostics.

- Use [Cloud Billing Reports](https://docs.cloud.google.com/billing/docs/how-to/reports)
  (Billing > Reports), select the billing account or permitted project, filter
  service to Spanner and choose project/time range; group by SKU for cost
  components. Visibility depends on billing permissions. Reporting is delayed,
  not a synchronous per-call bill.
- Use [Cost table](https://docs.cloud.google.com/billing/docs/how-to/cost-table)
  (Cost management > Cost table) and invoices/statements for billing-period
  details. Unfiltered defaults reconcile to invoice/statement totals; filters
  change totals. Reports uses "Billing period", while Cost table uses
  "Invoice month"; these are not necessarily calendar-month usage.
- Optional [BigQuery billing export](https://docs.cloud.google.com/billing/docs/how-to/export-data-bigquery)
  supports operator-managed analysis, not exact SQL-request prices.
  Storing/querying export data incurs BigQuery charges. The SDK neither sets
  up exports nor contacts Billing.

Request/attempt detail, native verbose access, management aggregation and
MultiCloud-owned OTel/exporter integrations remain separate follow-ups.

### Structured Logging

Existing providers use SLF4J for diagnostics; levels and coverage vary by
provider/operation. This return API does not change logging configuration:

```
cosmos.error op=read db=mydb col=users statusCode=408 subStatus=20001 activityId=abc message=...
dynamo.error op=upsert table=mydb__users requestId=xyz awsErrorCode=ProvisionedThroughputExceededException
```

This format is grep-friendly and compatible with log aggregation systems
(e.g., Azure Monitor, CloudWatch, Google Cloud Logging).

---

## Customizing the User-Agent

All provider clients (Cosmos, DynamoDB, Spanner) automatically stamp outgoing
requests with a canonical SDK user-agent token of the form:

```
multiclouddb-sdk-java/<sdk-version> (<jvm-version>; <os-name> <os-version>)
```

You can append your own identifier to this token via the configuration
builder. This is useful for downstream identification of applications,
frameworks, or tenants in provider-side telemetry.

### Why Set a Suffix?

- Distinguish traffic from different applications sharing the same SDK
  version (e.g., `my-app/1.2.3`)
- Identify a framework or library that wraps this SDK (e.g.,
  `acme-data-layer/4.0`)
- Tag traffic from a specific tenant or environment for support and
  diagnostics

### Configuring the Suffix

```java
MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
    .provider(ProviderId.COSMOS)
    .connection("endpoint", "https://my-account.documents.azure.com:443/")
    .connection("key", "...")
    .userAgentSuffix("my-app/1.2.3")
    .build();

MulticloudDbClient client = MulticloudDbClientFactory.create(config);
```

The suffix is optional. Pass `null` to clear a previously-set value when
deriving a new builder from an existing config.

### Resulting Header Format

When a suffix is configured, providers append it to the canonical token,
separated by a single space:

```
multiclouddb-sdk-java/0.1.0-beta.1 (17.0.5; Mac OS X 14.4) my-app/1.2.3
```

Provider-specific notes:

- **Cosmos** - sent as the `User-Agent` HTTP header.
- **DynamoDB** - contributed via `ClientOverrideConfiguration#putAdvancedOption`
  with `SdkAdvancedClientOption.USER_AGENT_SUFFIX`. The AWS SDK appends this
  to its own `aws-sdk-java/...` token.
- **Spanner** - contributed via gax `FixedHeaderProvider` for the gRPC
  `user-agent` metadata. The gax channel preserves and merges with the
  underlying gRPC default user-agent.

### Validation Rules

The setter enforces strict rules to protect the user-agent header from
injection of CR/LF or other control characters that could break framing in
HTTP/2 or HTTP/1.1 transports:

| Rule              | Limit                                              |
| ----------------- | -------------------------------------------------- |
| Maximum length    | 256 characters                                     |
| Allowed code points | Printable US-ASCII (0x20–0x7E) + horizontal tab (0x09) |
| Disallowed        | CR (0x0D), LF (0x0A), NUL, other control chars     |

Violations throw `IllegalArgumentException` from the builder setter, before
any client is constructed:

```java
MulticloudDbClientConfig.Builder builder = MulticloudDbClientConfig.builder();

// Throws IllegalArgumentException - contains newline
builder.userAgentSuffix("my-app\nv1.0");

// Throws IllegalArgumentException - too long
builder.userAgentSuffix("x".repeat(257));
```

If a `null` value is passed, the suffix is cleared and providers send only
the canonical SDK token.
