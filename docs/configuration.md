# Configuration Reference

All configuration flows through `MulticloudDbClientConfig` or a `.properties` file.
Select a provider and supply its connection and auth properties.

There is no client-level POJO mapper or JSON serializer option. Cursor
persistence receives [application-owned callbacks](guide.md#application-owned-json-processing)
on each `toToken`/`fromToken` call; CRUD, queries and in-memory cursors need none.

---

## Common Properties

| Property | Description | Example |
|----------|-------------|---------|
| `multiclouddb.provider` | Provider ID | `cosmos`, `dynamo`, `spanner` |
| `multiclouddb.feature.*` | Feature flags | Provider-specific opt-ins |

### Native diagnostics logging

The Java builder's `nativeDiagnosticsEnabled(true)` logs available native details.
It is disabled by default and has no `.properties` key.

- Cosmos point/query responses: `CosmosDiagnostics`.
- DynamoDB point responses: consumed capacity; query responses also include HTTP headers.
- Spanner: no comparable native diagnostics object.

Change-feed, cursor-discovery and management calls do not support this opt-in.

Application log levels still apply. Cosmos point details use INFO, or WARN when
slow/high-RU thresholds are exceeded, without duplication. Existing slow/error
logging is independent of this flag. Native output may contain sensitive data
and incur rendering overhead; control its access, retention and redaction.

---

## Azure Cosmos DB

=== "Emulator (local)"

    ```properties
    multiclouddb.provider=cosmos
    multiclouddb.connection.endpoint=https://localhost:8081
    multiclouddb.connection.key=C2y6yDjf5/R+ob0N8A7Cgv30VRDJIWEHLM+4QDU5DE2nQ9nDuVTqobD4b8mGGyPMbIZnqyMsEcaGQy67XIw/Jw==
    ```

=== "Azure Cloud (key-based)"

    ```properties
    # ⚠ Not recommended for production - use Entra ID (see next tab)
    multiclouddb.provider=cosmos
    multiclouddb.connection.endpoint=https://your-account.documents.azure.com:443/
    multiclouddb.connection.key=your-master-key
    ```

=== "Azure Identity (Entra ID) - Recommended"

    ```properties
    multiclouddb.provider=cosmos
    multiclouddb.connection.endpoint=https://your-account.documents.azure.com:443/
    # No key - uses DefaultAzureCredential (Managed Identity, Azure CLI, etc.)
    # multiclouddb.connection.tenantId=your-tenant-id   # optional, for multi-tenant
    ```

| Key | Description |
|-----|-------------|
| `multiclouddb.connection.endpoint` | Required, non-blank Cosmos DB account URI or emulator URI |
| `multiclouddb.connection.key` | Master key (omit for Azure Identity auth) |
| `multiclouddb.connection.tenantId` | Azure AD tenant ID (optional, for Entra ID) |
| `multiclouddb.connection.consistencyLevel` | Read consistency override (optional — see below) |

### Authentication Modes

!!! tip "Recommended: Use identity-based authentication"

    Key-based / shared-key authentication is supported for local development
    and emulator use. For production workloads, **always use identity-based auth**
    (Entra ID for Cosmos DB, IAM roles for DynamoDB, GCP service accounts for Spanner).

- **Azure Identity / Entra ID** (**recommended**) - when no key is provided, uses `DefaultAzureCredential`
  (supporting Managed Identity, Azure CLI, environment variables, and the full
  Azure credential chain)
- **Master key** - when `connection.key` is provided, uses shared-key authentication.
  Suitable for local emulator development only.

### Opt-in live authentication test

The conformance module's `live-cosmos` Maven profile selects a real
`LiveCosmosEntraAuthenticationTest`, excluded from default, unit, and emulator
builds. It replaces the emulator test configuration and requires an explicit
`-Dcosmos.endpoint` live HTTPS account URI. The hostname is case-insensitive.
Before client construction, the test requires
`AZURE_TOKEN_CREDENTIALS=AzureCliCredential` and rejects an inherited
`cosmos.key`; it supplies only the endpoint to the SDK.

The test creates, reads back, and deletes a UUID-keyed document in the dedicated
`multiclouddb-live-ci` database and `sentinel` container, with partition key
`/partitionKey`. These resources and the identity's scoped data-plane permissions
must already exist. It does not provision resources. Cleanup errors fail the test
without masking an earlier create or read failure; hard cancellation or timeout
can still leave a document behind. This Cosmos-specific authentication smoke
test is not a new portable SDK capability or the full cross-provider conformance
suite.

The ADO pipeline runs additional preflight and result checks; using the Maven
profile alone does not provide those protections. See the
[pipeline scripts and no-auth harness](https://github.com/microsoft/multiclouddb-sdk-for-java/tree/main/scripts/live-cosmos)
for the test contract. No-auth harness success is not evidence that a live
account's identity or permissions are configured.

### Transport Defaults

The provider always uses **Gateway mode with HTTP/2 enabled**. Connection mode
and HTTP version are intentionally not configurable. HTTP/2 is required for
Gateway V2 and newer Cosmos features supported by Multicloud DB.
See [Architecture - Cosmos Gateway Transport](architecture.md#cosmos-gateway-transport)
for the design rationale and service/SDK boundary.

#### Automatic Gateway version selection

Multicloud DB does not expose a Gateway V1/V2 selector. The Cosmos account
response advertises whether Gateway V2 endpoints are available. With Gateway
mode and HTTP/2 enabled, Azure Cosmos DB SDK 4.82 probes an advertised endpoint
and routes eligible data-plane requests through Gateway V2 only after a
successful probe. If the account does not advertise Gateway V2 or the probe
does not succeed, routing remains on Gateway V1. Metadata and other ineligible
operations may also continue to use Gateway V1.

The wrapper neither reads nor writes Azure SDK internal thin-client flags.
Gateway version remains controlled by Cosmos account configuration and native
SDK routing logic rather than a Multicloud DB connection property.

After successful client construction, the provider emits one INFO log with
Gateway mode, HTTP/2 enablement, and automatic Gateway routing selection. This is a
configuration snapshot, not a negotiated route, because selection occurs after
construction and may vary by request.

#### Removed transport settings

`connectionMode`, `gatewayHttp2Enabled`, and the pre-release
`gatewayV2Enable`/`thinClientEnabled` keys are rejected instead of being
silently ignored. Their presence throws `IllegalArgumentException` with
migration guidance before native builder construction, credential work, or
network I/O, even for fixed-equivalent values such as `connectionMode=gateway`
or `gatewayHttp2Enabled=true`.

Remove all four keys from existing configuration; no replacement transport
setting is needed. Gateway mode and HTTP/2 are fixed, while Gateway version
selection belongs to the account and Azure SDK. The public connection-mode
constants are also removed. Applications that require Direct/RNTBD must
construct and use an Azure SDK client directly, outside the portable wrapper.

### Consistency Level

When `multiclouddb.connection.consistencyLevel` is **not** set, read requests inherit the account's
configured default consistency level (set in the Azure portal or ARM template).

When the property **is** set, the level is configured once on the underlying `CosmosClientBuilder`
and the Cosmos DB SDK applies it to every read (point-reads and queries) issued from that client
instance. Writes are unaffected — Cosmos DB write durability is independent of the consistency setting.

**Valid values** (case-insensitive):

| Value | Description |
|-------|-------------|
| `STRONG` | Linearizability — reads guaranteed to see the latest committed write |
| `BOUNDED_STALENESS` | Reads lag behind writes by at most a configured number of versions or time |
| `SESSION` | Consistent within a single client session (default for new accounts) |
| `CONSISTENT_PREFIX` | Reads never see out-of-order writes but may lag behind |
| `EVENTUAL` | Lowest latency; reads may return stale data |

> **Note:** Any non-aggregate query without an explicit `ORDER BY` has
> `ORDER BY c.id ASC` appended automatically, including single-partition queries
> (see [Compatibility — Result-set ordering](compatibility.md#result-set-ordering)).
> Aggregate and `GROUP BY` queries are excluded from this default ordering behavior.
> Selecting EVENTUAL consistency reduces per-item read cost but does not eliminate
> the sort-merge RU overhead introduced by this default ordering.

!!! warning "Override must be ≤ account default"
    The client-level override must be **equal to or weaker** than the account's default consistency level.
    For example, if the account is configured for `SESSION`, you may override to `CONSISTENT_PREFIX` or
    `EVENTUAL`, but **not** to `BOUNDED_STALENESS` or `STRONG`. Specifying a stronger level than the
    account default causes a runtime error from the Cosmos DB service.

!!! warning "SESSION default and read-your-own-writes (RYOW) guarantees"
    Cosmos DB uses session tokens to guarantee read-your-own-writes (RYOW) when the
    account default is `SESSION`. Overriding reads to `EVENTUAL` or `CONSISTENT_PREFIX`
    abandons session token tracking for those requests — subsequent reads may not reflect
    writes made in the same client session. This does **not** produce a runtime error
    (the override is still valid since it is weaker than `SESSION`), making it a silent
    semantic change. If RYOW semantics are required, keep the override at `SESSION` or
    omit the property entirely.

!!! note "Client-level setting"
    `consistencyLevel` is configured once at client construction and applies uniformly to
    all read operations from that client instance. Writes are not affected — Cosmos DB
    ignores consistency overrides on write operations at the service level. To use different
    consistency levels for different reads, create separate `MulticloudDbClient` instances
    with the desired override.

**Example** — use eventual consistency for reads while keeping the account default for everything else:

```properties
multiclouddb.connection.consistencyLevel=EVENTUAL
```

---

## Amazon DynamoDB

=== "DynamoDB Local"

    ```properties
    multiclouddb.provider=dynamo
    multiclouddb.connection.endpoint=http://localhost:8000
    multiclouddb.connection.region=us-east-1
    multiclouddb.auth.accessKeyId=fakeMyKeyId
    multiclouddb.auth.secretAccessKey=fakeSecretAccessKey
    ```

=== "AWS Cloud"

    ```properties
    # ⚠ Static credentials shown for reference - use IAM roles in production
    multiclouddb.provider=dynamo
    # No endpoint - uses the AWS default endpoint for the region
    multiclouddb.connection.region=us-east-1
    multiclouddb.auth.accessKeyId=your-access-key
    multiclouddb.auth.secretAccessKey=your-secret-key
    ```

| Key | Description |
|-----|-------------|
| `multiclouddb.connection.endpoint` | DynamoDB Local URI (omit for AWS) |
| `multiclouddb.connection.region` | AWS region (e.g., `us-east-1`) |
| `multiclouddb.auth.accessKeyId` | AWS access key ID |
| `multiclouddb.auth.secretAccessKey` | AWS secret access key |

!!! note "DynamoDB table naming"

    DynamoDB has no native "database" concept. The `ResourceAddress` database
    and collection are composed into a single table name using the pattern
    `database__collection` (double underscore separator).

---

## Google Cloud Spanner

!!! info "Development module version"

    For this Map-based API, install the same source revision and use Spanner
    `0.1.0-beta.1-SNAPSHOT` with API `0.1.0-beta.2-SNAPSHOT`.
    See [Quick Start](getting-started.md#2-add-dependencies); an older released
    artifact is not a substitute for this development API.

=== "Emulator"

    ```properties
    multiclouddb.provider=spanner
    multiclouddb.connection.projectId=test-project
    multiclouddb.connection.instanceId=test-instance
    multiclouddb.connection.databaseId=test-database
    multiclouddb.connection.emulatorHost=localhost:9010
    ```

=== "GCP Cloud"

    ```properties
    multiclouddb.provider=spanner
    multiclouddb.connection.projectId=my-gcp-project
    multiclouddb.connection.instanceId=my-instance
    multiclouddb.connection.databaseId=my-database
    ```

| Key | Description |
|-----|-------------|
| `multiclouddb.connection.projectId` | GCP project ID |
| `multiclouddb.connection.instanceId` | Spanner instance ID |
| `multiclouddb.connection.databaseId` | Spanner database ID |
| `multiclouddb.connection.emulatorHost` | Emulator host:port (omit for GCP) |
| `multiclouddb.connection.changeStream.<collection>` | Per-collection change-stream name override (optional). Defaults to `<collection>_changes`. **By default** the change stream must be provisioned out of band with `CREATE CHANGE STREAM <name> FOR <collection> OPTIONS (value_capture_type='NEW_ROW')` — the SDK does not create change streams. **Exception:** when the caller opts in via `MulticloudDbClientConfig.changeFeed(ChangeFeedConfig.builder().extendedRetention(d).build())`, `ensureContainer(...)` emits the DDL itself (including `OPTIONS (value_capture_type = 'NEW_ROW', retention_period = '…')`) and resolves the stream name through this override so producer and reader stay in sync. See `docs/guide.md` → *"Extending change-feed history beyond 24 hours"*. |

---

## Change-Feed Configuration (opt-in)

**Temporarily disabled:** all built-in providers report `CHANGE_FEED` and
`EXTENDED_CHANGE_FEED_HISTORY` unsupported pending the finalized cursor API.
The configuration types are retained, but the extended-retention example below
is rejected at client construction with `UNSUPPORTED_CAPABILITY`
(`reason=extended_retention_unavailable`), before native clients are opened.
There is no configuration override that bypasses this release's capability gate.

Beyond the per-collection `changeStream.<collection>` *connection* override
above, change-feed–specific behavioural knobs live on
`MulticloudDbClientConfig.changeFeed(ChangeFeedConfig)`:

```java
MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
    .provider(ProviderId.SPANNER)
    .changeFeed(ChangeFeedConfig.builder()
        .extendedRetention(Duration.ofDays(7))  // > 24 h; opt-in only
        .build())
    .build();
```

| Setter | Default | Purpose |
|---|---|---|
| `ChangeFeedConfig.Builder.extendedRetention(Duration)` | unset | Requests server-side change-feed history beyond 24 h. Must be strictly > 24 h. Currently fails fast at client-build time with `UNSUPPORTED_CAPABILITY(reason="extended_retention_unavailable")` on all built-in providers. |

Callers that never invoke `changeFeed(...)` can continue CRUD, queries and
ordinary provisioning without initializing feed readers. The default does not
enable Change Feed or its 24-hour read path while the capability is disabled.

---
## Programmatic Configuration

You can also configure the client programmatically using the builder:

```java
MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
    .provider(ProviderId.COSMOS)
    .connection("endpoint", "https://localhost:8081")
    .connection("key", "your-key")
    .build();

MulticloudDbClient client = MulticloudDbClientFactory.create(config);
```

---

## Resource Provisioning

The SDK can provision databases and containers/tables automatically:

```java
// Define your schema: database name → list of collection/table names
Map<String, List<String>> schema = Map.of(
    "admin-db",    List.of("tenants"),
    "acme-risk-db", List.of("portfolios", "positions", "risk_metrics")
);

// Single call - SDK handles parallel creation internally
client.provisionSchema(schema);
```

| Provider | Database Phase | Container/Table Phase |
|----------|---------------|----------------------|
| **Cosmos DB** | Creates databases in parallel | Creates containers in parallel |
| **DynamoDB** | No-op (no native database concept) | Creates tables in parallel, waits for ACTIVE |
| **Spanner** | No-op (database set at client construction) | Creates tables in parallel |

See the [Developer Guide](guide.md#provisioning-resources-with-provisionschema)
for the full provisioning reference.

---

## Custom User-Agent

Append your own identifier to the SDK user-agent for downstream diagnostics:

```java
MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
    .provider(ProviderId.COSMOS)
    .connection("endpoint", "https://my-account.documents.azure.com:443/")
    .userAgentSuffix("my-app/1.2.3")
    .build();
```

Results in: `multiclouddb-sdk-java/0.1.0-beta.1 (17.0.5; Windows 11) my-app/1.2.3`
