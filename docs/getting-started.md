# Quick Start

Get up and running with the Multicloud DB SDK in minutes.

---

## Prerequisites

| Tool | Version | Required For |
|------|---------|-------------|
| JDK  | 17+     | Build and run |
| Maven | 3.9+   | Build |

```bash
java -version    # must be 17 or newer
mvn -version     # must be 3.9+
```

---

## 1. Build from Source

This guide targets the **development Map-based API in this revision**. Released
beta artifacts have different point-read/change-feed signatures. Check out the
branch or commit that matches the documentation you are reading before
installing. A fresh clone starts on the repository's default branch; if you are
reading another revision, switch to that revision first.

```bash
git clone https://github.com/microsoft/multiclouddb-sdk-for-java.git
cd multiclouddb-sdk-for-java
# Check out the matching documentation revision before this install.
mvn clean install -DskipTests
```

---

## 2. Add Dependencies

Add the portable API as a compile dependency and one or more providers as
runtime dependencies. These versions match the root POM of this checkout;
`mvn install` does not redirect an explicitly declared released version to a
SNAPSHOT:

```xml
<!-- Portable API (compile scope) -->
<dependency>
    <groupId>com.microsoft.multiclouddb</groupId>
    <artifactId>multiclouddb-api</artifactId>
    <version>0.1.0-beta.2-SNAPSHOT</version>
</dependency>

<!-- Pick a provider (runtime scope - swap without recompiling) -->
<dependency>
    <groupId>com.microsoft.multiclouddb</groupId>
    <artifactId>multiclouddb-provider-cosmos</artifactId>
    <version>0.1.0-beta.2-SNAPSHOT</version>
    <scope>runtime</scope>
</dependency>
```

??? note "Add more providers"

    You can include multiple providers in the same project. Each is discovered
    via `ServiceLoader` and selected by `ProviderId` at runtime:

    ```xml
    <dependency>
        <groupId>com.microsoft.multiclouddb</groupId>
        <artifactId>multiclouddb-provider-dynamo</artifactId>
        <version>0.1.0-beta.2-SNAPSHOT</version>
        <scope>runtime</scope>
    </dependency>
    ```

    Spanner has an independent module version. After installing this same
    reactor locally, use:

    ```xml
    <dependency>
        <groupId>com.microsoft.multiclouddb</groupId>
        <artifactId>multiclouddb-provider-spanner</artifactId>
        <version>0.1.0-beta.1-SNAPSHOT</version>
        <scope>runtime</scope>
    </dependency>
    ```

Use the source-installed versions together. These coordinates do not claim a
published Map-API release. If you choose a released beta instead, use that
release's documentation and migrate before using the examples below.

---

## 3. Write Portable Code

The following examples target the coordinated development SNAPSHOT reactor,
not the previous released beta signatures. See
[application mapping and migration](guide.md#application-owned-mapping).
Create `src/main/resources/app.properties` from Step 6. This is an instance-method
fragment with the shown imports; declare or handle `java.io.IOException`.

```java
import com.multiclouddb.api.*;
import com.multiclouddb.api.changefeed.*;
import java.util.Map;
import java.util.Properties;

// Configure - provider selected entirely by config, not code
Properties props = new Properties();
props.load(getClass().getResourceAsStream("/app.properties"));

ProviderId provider = ProviderId.fromId(props.getProperty("multiclouddb.provider"));

MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
        .provider(provider)
        .connection("endpoint", props.getProperty("multiclouddb.connection.endpoint"))
        // Auth properties (key, credentials, etc.) are loaded from the
        // properties file. See Configuration Reference for recommended
        // identity-based auth patterns for each provider.
        .build();

// Create client via ServiceLoader discovery
try (MulticloudDbClient client = MulticloudDbClientFactory.create(config)) {

// CRUD - same code for every provider
Map<String, Object> doc = Map.of(
        "title", "Buy groceries",
        "completed", false
);

ResourceAddress todos = new ResourceAddress("mydb", "todos");
MulticloudDbKey key = MulticloudDbKey.of("todo-1", "todo-1");

client.upsert(todos, key, doc);                  // Create or replace
DocumentResult result = client.read(todos, key); // Point read
Map<String, Object> document = result == null ? null : result.document(); // Null if missing
client.delete(todos, key);                       // Delete
}
```

---

## 4. Query with Portable Expressions

Write a WHERE-clause filter once - the SDK translates it for each provider:

Run this fragment inside the open-client `try` block above. Later feed fragments
also require an open client; the snippets are method-body examples, not separate
top-level Java statements.

```java
QueryRequest query = QueryRequest.builder()
        .expression("status = @status AND category = @cat")
        .parameters(Map.of("status", "active", "cat", "shopping"))
        .maxPageSize(25)
        .build();

QueryPage page = client.query(todos, query);
for (Map<String, Object> item : page.items()) {
    System.out.println(item);
}
```

The same expression produces different native queries per provider:

| Provider | Generated Native Query |
|----------|----------------------|
| **Cosmos DB** | `SELECT * FROM c WHERE (c.status = @status AND c.category = @cat)` |
| **DynamoDB** | `SELECT * FROM "todos" WHERE (status = ? AND category = ?)` |
| **Spanner** | `SELECT * FROM todos WHERE (status = @status AND category = @cat)` |

---

## 5. Native Query Escape Hatch

When you need provider-specific query syntax, use `nativeExpression()`:

=== "Cosmos DB"

    ```java
    QueryRequest q = QueryRequest.builder()
            .nativeExpression("SELECT * FROM c WHERE c.title LIKE '%flight%'")
            .maxPageSize(25)
            .build();
    ```

=== "DynamoDB"

    ```java
    QueryRequest q = QueryRequest.builder()
            .nativeExpression("SELECT * FROM \"todos\" WHERE begins_with(title, 'Ship')")
            .maxPageSize(25)
            .build();
    ```

=== "Spanner"

    ```java
    QueryRequest q = QueryRequest.builder()
            .nativeExpression("SELECT * FROM todos WHERE STARTS_WITH(title, 'Ship')")
            .maxPageSize(25)
            .build();
    ```

---

## 6. Switch Providers

Change **only** the properties file - no code changes required:

!!! warning "Use identity-based authentication in production"

    The examples below use **key-based auth for local emulators only**.
    For production workloads, use identity-based authentication:
    Azure Entra ID for Cosmos DB, IAM roles for DynamoDB, or
    GCP service accounts for Spanner.
    See the [Configuration Reference](configuration.md) for details.

=== "Cosmos DB"

    ```properties
    # Local emulator only - do not use key-based auth in production
    multiclouddb.provider=cosmos
    multiclouddb.connection.endpoint=https://localhost:8081
    multiclouddb.connection.key=C2y6yDjf5/R+ob0N8A7Cgv30VRDJIWEHLM+4QDU5DE2nQ9nDuVTqobD4b8mGGyPMbIZnqyMsEcaGQy67XIw/Jw==
    ```

=== "DynamoDB"

    ```properties
    # Local emulator only - do not use static credentials in production
    multiclouddb.provider=dynamo
    multiclouddb.connection.endpoint=http://localhost:8000
    multiclouddb.connection.region=us-east-1
    multiclouddb.auth.accessKeyId=fakeMyKeyId
    multiclouddb.auth.secretAccessKey=fakeSecretAccessKey
    ```

=== "Spanner"

    ```properties
    multiclouddb.provider=spanner
    multiclouddb.connection.projectId=my-gcp-project
    multiclouddb.connection.instanceId=my-instance
    multiclouddb.connection.databaseId=my-database
    ```

---

## 7. Read Change Events

Subscribe to inserts, updates and deletes with three primitives —
`ChangeFeedCursor` (opaque, persistable position), `listCursors` (one cursor
per provider partition), and `readChanges` (one page at a time).

Before running this persistence example, register the
[client-level JSON callback pair](guide.md#client-level-cursor-serialization)
with `changeFeedCursorSerialization(CursorJson::write, CursorJson::read)` on
the client config builder. The callbacks are required only for encode/decode,
not for in-memory change-feed reads.
`persist(String)` below is your application's durable checkpoint function, not
an SDK method. Supply its implementation before compiling
this method-body fragment; handle interruption or declare `InterruptedException`.

```java
ResourceAddress orders = new ResourceAddress("appdb", "orders");

// Start from the live tip — historical events are skipped.
ChangeFeedCursor cursor = ChangeFeedCursor.now();

while (true) {
    ChangeFeedPage page = client.readChanges(orders, cursor);

    for (ChangeEvent ev : page.events()) {
        System.out.printf("%s %s @ %s%n",
                ev.type(), ev.key(), ev.commitTimestamp());
    }

    cursor = page.nextCursor();
    persist(client.encodeChangeFeedCursor(cursor)); // resume from this point on restart

    if (!page.hasMore()) Thread.sleep(500);
}
```

> **Provisioning required.** Cosmos containers must enable AVAD mode for the
> SDK to surface `DELETE`; DynamoDB tables need `StreamSpecification(NEW_AND_OLD_IMAGES)`;
> Spanner needs `CREATE CHANGE STREAM <collection>_changes FOR <collection>
> OPTIONS (value_capture_type = 'NEW_ROW')`. See [guide.md - Change Feeds](guide.md#change-feeds)
> for full setup, multi-thread patterns, expired-cursor recovery, and
> per-provider semantics.

---

## Next Steps

- [Configuration Reference](configuration.md) - full connection and auth properties per provider
- [Developer Guide](guide.md) - keys, CRUD semantics, query DSL, partitioning, multi-tenant patterns
- [Provider Compatibility](compatibility.md) - capability matrix and error mapping
- [Samples](https://github.com/microsoft/multiclouddb-sdk-for-java-samples) - TODO app, Risk Analysis Platform, and Portable CRUD + Query sample
