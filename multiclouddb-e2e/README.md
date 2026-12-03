# Multicloud DB E2E Tests

End-to-end portability tests for the Multicloud DB SDK. Runs the **same CRUD
code** against Azure Cosmos DB, Amazon DynamoDB, or Google Cloud Spanner by
switching a single properties file — no code changes required.

---

## Prerequisites

This in-repository application uses the development Map API (`Main` creates Maps
and reads `DocumentResult.document()`); it does not need application Jackson or
cursor JSON callbacks for its CRUD/query flow. Its POM inherits the coordinated
module versions from the root POM. Build this same revision before running it;
see [development dependencies and migration](../docs/getting-started.md).
Running `exec:java` contacts the configured provider and is not a unit/snippet check.

1. **Java 17+** and **Maven 3.8+** installed.
2. **Build the SDK** from the repo root (populates your local `~/.m2`):
   ```bash
   mvn install -DskipTests
   ```
3. **Set up credentials** for the provider(s) you want to test (see
   [Configuration](#configuration) below).

---

## Configuration

Properties files are **not committed** (they contain credentials). Use the
provided templates to create your local copies:

```bash
cd multiclouddb-e2e/src/main/resources

cp cosmos.properties.template   cosmos.properties
cp dynamo.properties.template   dynamo.properties
cp spanner.properties.template  spanner.properties
```

Then open the copied file and replace the `<placeholder>` values.

---

## Running the tests

All commands are run from the **repo root**. The `process-resources` phase
ensures your local `*.properties` files are copied to `target/classes/` before
the app starts.

### Azure Cosmos DB

1. Fill in `multiclouddb-e2e/src/main/resources/cosmos.properties`:
   ```properties
   multiclouddb.connection.endpoint=https://<your-account>.documents.azure.com:443/
   multiclouddb.connection.key=<your-primary-key>
   ```
   Find these in **Azure Portal → Cosmos DB account → Keys**.

2. Run:
   ```bash
   mvn -pl multiclouddb-e2e process-resources exec:java
   # or explicitly:
   mvn -pl multiclouddb-e2e process-resources exec:java -Dmulticlouddb.config=cosmos.properties
   ```

### Amazon DynamoDB

1. Fill in `multiclouddb-e2e/src/main/resources/dynamo.properties`:
   ```properties
   multiclouddb.connection.region=us-east-1
   # Optional static credentials (leave commented to use default credential chain):
   # multiclouddb.auth.accessKeyId=<your-access-key-id>
   # multiclouddb.auth.secretAccessKey=<your-secret-access-key>
   ```

2. Run:
   ```bash
   mvn -pl multiclouddb-e2e process-resources exec:java -Dmulticlouddb.config=dynamo.properties
   ```

### Google Cloud Spanner

1. Fill in `multiclouddb-e2e/src/main/resources/spanner.properties`:
   ```properties
   multiclouddb.connection.projectId=<your-gcp-project-id>
   multiclouddb.connection.instanceId=<your-spanner-instance-id>
   multiclouddb.connection.databaseId=<your-spanner-database-id>
   ```

2. Authenticate:
   ```bash
   gcloud auth application-default login
   ```

3. Before running, provision the configured `products` table with the SDK's
   standard `partitionKey`, `sortKey` and `data` columns, plus nullable product
   columns: `id STRING(MAX)`, `name STRING(MAX)`, `category STRING(MAX)`,
   `price FLOAT64`, and `inStock BOOL`. `ensureContainer()` creates the standard
   columns only; it does not add these application columns. Both warm-up and
   product creation use them before the partial-update capability check.

4. Run:
   ```bash
   mvn -pl multiclouddb-e2e process-resources exec:java -Dmulticlouddb.config=spanner.properties
   ```

---

## What the tests do

Each run exercises the full CRUD surface on a `products` collection:

| Step | Operation | SDK method |
|------|-----------|------------|
| 1 | Create 5 products | `client.upsert(...)` |
| 2 | Read one by ID | `client.read(...)` |
| 3 | Partially update a product when `partial_update` is supported | `client.update(...)` |
| 4 | Verify changed price/stock and preserved name/category | `client.read(...)` |
| 5 | List all (paged) | `client.query(...)` |
| 6 | Filter by category | `client.query(expression)` |
| 7 | Filter in-stock + price | `client.query(expression)` |
| 8 | Delete one item | `client.delete(...)` |
| 9 | Confirm deletion and NOT_FOUND response | `client.read(...)` and `client.query(...)` |
| 10 | Cleanup all items | `client.delete(...)` |

The harness checks common response diagnostics, read-miss `NOT_FOUND`, and native
status/consumption when available. After deletion it polls stale reads every
100 ms for up to 10 seconds; SDK calls retain their own timeouts. Read errors,
invalid diagnostics, interruption or an exhausted polling budget fail the test.

Invalid native RU/capacity cannot be injected here. Provider unit tests use mocks
to verify recovery without changing results or original errors, and captured
logs to check native logging opt-in and WARN output.

This product example uses ordinary price values; it does not verify numeric
boundaries. The shared [CRUD conformance tests](../multiclouddb-conformance/src/test/java/com/multiclouddb/conformance/CrudConformanceTests.java)
cover numeric limits, nested values, and read/query/rewrite behavior across
providers using schema-compatible fixtures.

The partial-update step runs on Cosmos DB and DynamoDB and is explicitly skipped
on Spanner. Atomic update does not guarantee immediate read visibility:
the sample polls reads for the full expected state with a five-second deadline
and 100 ms pauses, without repeating the write. Native read calls retain their
own timeout behavior. A non-converging result fails with the last observed state.
The sample does not claim TTL-expiry or native resulting-size parity.

---

## Switching providers

Edit the corresponding properties file in `src/main/resources/`, then pass it
via `-Dmulticlouddb.config`:

```
src/main/resources/
├── cosmos.properties    ← Azure Cosmos DB
├── dynamo.properties    ← Amazon DynamoDB
└── spanner.properties   ← Google Cloud Spanner
```

You can also override individual properties at the command line without editing
the file:

```bash
mvn -pl multiclouddb-e2e process-resources exec:java \
  -Dmulticlouddb.config=cosmos.properties \
  -Dmulticlouddb.connection.endpoint=https://myaccount.documents.azure.com:443 \
  -Dmulticlouddb.connection.key=<key>
```

---

## Project structure

```
multiclouddb-e2e/
├── pom.xml                              ← Child module POM; inherits SDK versions from parent
├── README.md
└── src/main/
    ├── java/com/microsoft/multiclouddb/e2e/
    │   ├── Main.java                    ← Entry point; orchestrates the E2E run
    │   └── ConfigLoader.java            ← Loads *.properties, builds SDK config
    └── resources/
        ├── cosmos.properties.template   ← Cosmos DB config template (committed)
        ├── dynamo.properties.template   ← DynamoDB config template (committed)
        ├── spanner.properties.template  ← Spanner config template (committed)
        ├── cosmos.properties            ← Your local credentials (git-ignored)
        ├── dynamo.properties            ← Your local credentials (git-ignored)
        ├── spanner.properties           ← Your local credentials (git-ignored)
        └── logback.xml                  ← Logging configuration
```

> ⚠️ **Never commit credentials** — `src/main/resources/*.properties` is broadly
> git-ignored. Only `*.properties.template` files (with placeholder values) are
> version-controlled. Any new `*.properties` file you add is automatically excluded.
