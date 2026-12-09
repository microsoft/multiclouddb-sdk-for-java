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
DocumentResult result = client.read(todos, key).result(); // null on a read miss
Map<String, Object> document = result == null ? null : result.document(); // Null if missing
client.delete(todos, key);                       // Delete
}
```

---

## 4. Query with Portable Expressions

Write a WHERE-clause filter once - the SDK translates it for each provider:

Run this fragment inside the open-client `try` block above. The snippets are
method-body examples, not separate top-level Java statements.

```java
QueryRequest query = QueryRequest.builder()
        .expression("status = @status AND category = @cat")
        .parameters(Map.of("status", "active", "cat", "shopping"))
        .maxPageSize(25)
        .build();

QueryPage page = client.query(todos, query).result();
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

## 7. Change Feed Availability

Change Feed is **temporarily disabled for this release** on Cosmos DB, DynamoDB
and Spanner. All built-in providers report `CHANGE_FEED` and
`EXTENDED_CHANGE_FEED_HISTORY` unsupported. The API remains available, but
`listCursors` and `readChanges` fail with `UNSUPPORTED_CAPABILITY`;
extended-retention configuration is rejected before native client construction.
Provisioning native feeds does not bypass the capability gate.

Re-enablement is tracked in
[microsoft/multiclouddb-sdk-for-java#145](https://github.com/microsoft/multiclouddb-sdk-for-java/issues/145)
after the cursor contract update is merged and validated. See
[Change Feeds](guide.md#change-feeds) for the retained API and future setup
examples; those examples are not currently enabled functionality.

---

## Next Steps

- [Configuration Reference](configuration.md) - full connection and auth properties per provider
- [Developer Guide](guide.md) - keys, CRUD semantics, query DSL, partitioning, multi-tenant patterns
- [Provider Compatibility](compatibility.md) - capability matrix and error mapping
- [Samples](https://github.com/microsoft/multiclouddb-sdk-for-java-samples) - TODO app, Risk Analysis Platform, and Portable CRUD + Query sample
