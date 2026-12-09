# Quickstart: Multicloud DB SDK (Java)

This quickstart describes intended usage of the SDK’s portable contract in Java.

## Goal
Run the same application code against Cosmos DB, DynamoDB, or Spanner by changing configuration only.

## Install this development revision

Follow [build from source](../../docs/getting-started.md#1-build-from-source)
and install the same checkout revision first. There is no `multiclouddb-bundle`.
For example, use API compile scope and Cosmos runtime scope:

```xml
<dependency>
	<groupId>com.microsoft.multiclouddb</groupId>
	<artifactId>multiclouddb-api</artifactId>
	<version>0.1.0-beta.2-SNAPSHOT</version>
</dependency>
<dependency>
	<groupId>com.microsoft.multiclouddb</groupId>
	<artifactId>multiclouddb-provider-cosmos</artifactId>
	<version>0.1.0-beta.2-SNAPSHOT</version>
	<scope>runtime</scope>
</dependency>
```

Gradle:

```gradle
dependencies {
	implementation "com.microsoft.multiclouddb:multiclouddb-api:0.1.0-beta.2-SNAPSHOT"
	runtimeOnly "com.microsoft.multiclouddb:multiclouddb-provider-cosmos:0.1.0-beta.2-SNAPSHOT"
}
```

For Gradle, enable `mavenLocal()` for the source-installed artifacts.
DynamoDB uses `0.1.0-beta.2-SNAPSHOT`; Spanner independently uses
`0.1.0-beta.1-SNAPSHOT`. Released beta dependencies do not expose these Map
signatures merely because a different SNAPSHOT has been installed.

## Minimal portable usage

1. Load configuration (provider selection + connection/auth details).
2. Construct `MulticloudDbClient` from configuration.
3. Use portable operations: `create`, `read`, `update`, `upsert`, `delete`, `query`.

### Example (illustrative)

Current development examples use `java.util.Map`; released beta point-read
ObjectNode and feed JsonNode access requires migration to neutral data.
Java fragments are method bodies with `com.multiclouddb.api.*` and
`java.util.Map` imports, an application-provided `config`, and an open client.

```java
MulticloudDbClient client = MulticloudDbClientFactory.create(config);

ResourceAddress resource = new ResourceAddress("db", "collection");
MulticloudDbKey key = MulticloudDbKey.of("partitionKey-123", "sortKey-456");
Map<String, Object> doc = Map.of("id", "123", "name", "Ada");

client.upsert(resource, key, doc);
DocumentResult got = client.read(resource, key).result();  // null if not found
client.delete(resource, key);

// Portable query expression — works on all providers without changes
QueryPage page1 = client.query(resource, QueryRequest.builder()
	.expression("status = @status AND STARTS_WITH(name, @prefix)")
	.parameter("status", "active")
	.parameter("prefix", "A")
	.maxPageSize(50)
	.build()).result();
```

## Portable Query Expressions (planned)

The SDK provides a portable query expression language using a SQL-subset WHERE clause syntax. The same expression produces equivalent results on Cosmos DB, DynamoDB, and Spanner.

### Basic filtering

```java
// Simple equality with named parameter
QueryRequest simple = QueryRequest.builder()
	.expression("status = @status")
	.parameter("status", "active")
	.build();

// Multiple conditions with AND/OR
QueryRequest complex = QueryRequest.builder()
	.expression("(status = @s1 OR status = @s2) AND priority > @minP")
	.parameter("s1", "active")
	.parameter("s2", "pending")
	.parameter("minP", 3)
	.build();

// Using portable functions
QueryRequest withFunctions = QueryRequest.builder()
	.expression("starts_with(name, @prefix) AND contains(description, @keyword)")
	.parameter("prefix", "cloud")
	.parameter("keyword", "database")
	.build();
```

### Supported operators and functions

**Operators**: `=`, `<>`, `<`, `>`, `<=`, `>=`, `AND`, `OR`, `NOT`, `IN (...)`, `BETWEEN ... AND ...`

**Portable functions** (available on all providers):
- `starts_with(field, value)` — string prefix match
- `contains(field, value)` — substring match
- `field_exists(field)` — check if field is present and non-null
- `string_length(field)` — character length of a string
- `collection_size(field)` — number of elements in an array/list

### IN and BETWEEN

```java
// IN operator
QueryRequest inQuery = QueryRequest.builder()
	.expression("status IN (@s1, @s2, @s3)")
	.parameter("s1", "active")
	.parameter("s2", "pending")
	.parameter("s3", "review")
	.build();

// BETWEEN operator
QueryRequest betweenQuery = QueryRequest.builder()
	.expression("priority BETWEEN @low AND @high")
	.parameter("low", 1)
	.parameter("high", 5)
	.build();
```

### Full scan (no filter)

```java
// Null/empty expression returns all items
QueryRequest fullScan = QueryRequest.builder()
	.pageSize(100)
	.build();
```

### Native expression mode (escape hatch)

When you need provider-specific features, use `nativeExpression` instead of `expression`:

```java
// Cosmos DB-specific: LIKE operator (not portable to DynamoDB)
QueryRequest cosmosNative = QueryRequest.builder()
	.nativeExpression("SELECT * FROM c WHERE c.name LIKE '%database%'")
	.build();

// DynamoDB-specific: PartiQL with provider-native syntax
QueryRequest dynamoNative = QueryRequest.builder()
	.nativeExpression("SELECT * FROM \"MyTable\" WHERE begins_with(\"name\", 'cloud')")
	.build();
```

> **Warning**: Native expressions are not portable. Running a native expression on a different provider will produce an error.

### Checking query capabilities

```java
// Check if a capability-gated feature is available before using it
if (client.capabilities().isSupported(Capability.LIKE)) {
	// Safe to use LIKE in a portable expression (Cosmos, Spanner)
}

if (client.capabilities().isSupported(Capability.ORDER_BY)) {
	// Safe to use ORDER BY
}
```

## Provider configuration

Pass the target collection or table in `ResourceAddress`, not in the provider's connection map.

### Cosmos DB

Environment variables / system properties:

| Variable | System Property | Description |
|----------|----------------|-------------|
| `COSMOS_ENDPOINT` | `cosmos.endpoint` | Account endpoint URL |
| `COSMOS_KEY` | `cosmos.key` | Account key |
| `COSMOS_DATABASE` | `cosmos.database` | Database name (default: `clouddb`) |
| `COSMOS_CONTAINER` | `cosmos.container` | Container name (default: `items`) |

```java
MulticloudDbClientConfig cosmosConfig = MulticloudDbClientConfig.builder()
	.provider(ProviderId.COSMOS)
	.connection(Map.of(
		"endpoint", "https://myaccount.documents.azure.com:443/",
		"key", System.getenv("COSMOS_KEY")))
	.build();
```

This key-based example assumes `COSMOS_KEY` is set. Omit the `key` entry to use Azure Identity.

### DynamoDB

Environment variables / system properties:

| Variable | System Property | Description |
|----------|----------------|-------------|
| `DYNAMO_ENDPOINT` | `dynamo.endpoint` | Endpoint override (for local emulator) |
| `DYNAMO_REGION` | `dynamo.region` | AWS region (default: `us-east-1`) |
| `DYNAMO_TABLE` | `dynamo.table` | Table name (default: `items`) |
| `AWS_ACCESS_KEY_ID` | — | AWS access key |
| `AWS_SECRET_ACCESS_KEY` | — | AWS secret key |

```java
MulticloudDbClientConfig dynamoConfig = MulticloudDbClientConfig.builder()
	.provider(ProviderId.DYNAMO)
	.connection("region", "us-west-2")
	.auth(Map.of())  // uses AWS default credential chain
	.build();
```

### Spanner

Environment variables / system properties:

| Variable | System Property | Description |
|----------|----------------|-------------|
| `SPANNER_PROJECT` | `spanner.project` | GCP project ID |
| `SPANNER_INSTANCE` | `spanner.instance` | Spanner instance name |
| `SPANNER_DATABASE` | `spanner.database` | Database name (default: `clouddb`) |
| `SPANNER_TABLE` | `spanner.table` | Table name (default: `items`) |
| `SPANNER_EMULATOR_HOST` | — | Emulator host (e.g., `localhost:9010`) |

```java
MulticloudDbClientConfig spannerConfig = MulticloudDbClientConfig.builder()
	.provider(ProviderId.SPANNER)
	.connection(Map.of(
		"projectId", "my-project",
		"instanceId", "my-instance",
		"databaseId", "my-db"))
	.auth(Map.of())  // uses Google default credentials
	.build();
```

## Provider-specific opt-ins
Provider-specific features/behaviors may be enabled via explicit configuration toggles when possible.

- Enabling an opt-in MUST produce a portability warning signal.
- Portable contract behavior remains the default if opt-ins are not enabled.

## Testing portability
- Run the shared conformance test suite against each provider configuration.
- Treat any documented exceptions as portability gaps that must be explicitly acknowledged.

---

## Result Set Control — Top N and ORDER BY

```java
// Get the 5 most recent positions for a portfolio (ORDER BY requires Cosmos or Spanner)
QueryRequest request = QueryRequest.builder()
    .expression("portfolioId = @pid")
    .parameters(Map.of("pid", "portfolio-alpha"))
    .partitionKey("portfolio-alpha")
    .orderBy("timestamp", SortDirection.DESC)
    .limit(5)
    .build();

QueryPage page = client.query(address, request, OperationOptions.defaults()).result();
page.items().forEach(System.out::println);
```

```java
// DynamoDB does not support ORDER BY — throws UNSUPPORTED_CAPABILITY
QueryRequest badRequest = QueryRequest.builder()
    .expression("status = @s")
    .parameters(Map.of("s", "active"))
    .orderBy("createdAt", SortDirection.ASC)  // capability-gated
    .build();
// On DynamoDB: throws MulticloudDbException(UNSUPPORTED_CAPABILITY)
```

```java
// Top N without ORDER BY works on all providers
QueryRequest limitOnly = QueryRequest.builder()
    .expression("status = @s")
    .parameters(Map.of("s", "active"))
    .limit(10)
    .build();
```

---

## Document TTL and Write Metadata

### Setting TTL on a document

```java
// Create a document that expires in 300 seconds (5 minutes)
OperationOptions optionsWithTtl = OperationOptions.builder()
    .ttlSeconds(300)
    .build();

client.create(address, key, document, optionsWithTtl);
// On Spanner: throws MulticloudDbException(UNSUPPORTED_CAPABILITY) — Spanner does not support row-level TTL
```

### Reading document metadata

```java
OperationOptions optionsWithMeta = OperationOptions.builder()
    .includeMetadata(true)
    .build();

DocumentResult result = client.read(address, key, optionsWithMeta).result();
Map<String, Object> doc = result == null ? null : result.document();
DocumentMetadata meta = result == null ? null : result.metadata();
if (meta != null) {
    if (meta.lastModified() != null) System.out.println("Last written: " + meta.lastModified());
    if (meta.version() != null) System.out.println("ETag: " + meta.version());
}
```

### Without metadata (backward compatible)

```java
// Existing callers: pass OperationOptions.defaults() — no metadata overhead
DocumentResult result = client.read(address, key, OperationOptions.defaults()).result();
Map<String, Object> doc = result == null ? null : result.document();
// Null means the item was not found; a present payload is detached and mutable.
```

---

## Write Validation and Native Size Limits

Create, update and upsert validate neutral input and at most **32 nested Map/List
levels below the root Map** before provider delegation. Root depth is zero;
empty containers count, scalars do not. Unsupported values, invalid keys,
non-finite numbers, cycles and excessive depth produce `INVALID_REQUEST`.

The existing 399 KiB logical JSON estimate has been removed. Native SDKs/services
enforce their own size limits, so identical data can succeed on one provider and
fail on another. Added keys, metadata and encoding affect final size. On Cosmos DB
and DynamoDB, the item size after a partial update includes unchanged fields.
Spanner does not support portable `update()`. A rejection may involve network calls
and cost; do not blindly retry an unchanged oversized write. Passing input
validation does not guarantee native success. See the
[guide](../../docs/guide.md#document-size-enforcement).

---

## Capability Checking for New Features

Before using capability-gated features, check provider support:

```java
CapabilitySet caps = client.capabilities();

// Check ORDER BY support
if (caps.isSupported(Capability.ORDER_BY)) {
    // Safe to use orderBy() on QueryRequest
}

// Check row-level TTL support
if (caps.isSupported(Capability.ROW_LEVEL_TTL)) {
    // Safe to set ttlSeconds on OperationOptions
}

// Check RESULT_LIMIT support (all three providers support this)
if (caps.isSupported(Capability.RESULT_LIMIT)) {
    // Safe to set limit() on QueryRequest
}
```
