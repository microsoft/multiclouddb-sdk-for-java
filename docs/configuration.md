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

### Operation defaults and request overrides

Choose the settings you want most requests to use when you create the client.
For example, you might want reads to request metadata and use a two-second
timeout. An `OperationOptions` object holds those settings. Pass it to
`defaultOptions(...)` on the client configuration builder to set them once.

After that, you don't need to pass options on every call. If one read needs
a longer timeout, pass just the new timeout. That read still requests metadata,
and the change doesn't affect later calls.

```java
var usualOptions = OperationOptions.builder()
        .timeout(Duration.ofSeconds(2))
        .includeMetadata(true)
        .build();
var config = MulticloudDbClientConfig.builder()
        .provider(ProviderId.DYNAMO)
        .connection("region", "us-east-1")
        .defaultOptions(usualOptions)
        .build();

try (var client = MulticloudDbClientFactory.create(config)) {
    // Use the client's settings: two seconds, with metadata.
    client.read(address, key);

    // Change only the timeout for this read. Metadata is still requested.
    client.read(address, key, OperationOptions.withTimeout(Duration.ofSeconds(5)));

    // Turn off metadata for this read. The timeout is still two seconds.
    client.read(address, key, OperationOptions.builder().includeMetadata(false).build());
}
```

If you need to pass an options object but don't want to change anything, use
`OperationOptions.defaults()`. It returns an object with no settings of its
own, just like `OperationOptions.builder().build()`. Passing either is the same
as leaving out the options argument. Neither resets a setting you chose for
the client.

Timeouts are hints, not portable deadlines. A `null` options **argument** is
not the same as omitting it: CRUD and query pass it through unchanged, while
`readChanges` rejects it.

**Upgrade note:** Previously, the SDK ignored `ttlSeconds` in the client defaults.
After upgrading, `create()` and `upsert()` inherit that TTL even if the request
passes `OperationOptions.defaults()` or overrides only its timeout. On a
TTL-enabled Cosmos DB container or DynamoDB table, replacing a previously
non-expiring item with `upsert()` can give it an expiry. Upgrading alone does
not change stored items or enable TTL on the server.

If only some items should receive an SDK TTL, leave the client TTL unset and
supply a positive `ttlSeconds` on those writes. The
[TTL rules for partial updates](guide.md#ttl-on-partial-updates) are unchanged.

### Native diagnostics logging

The Java builder's `nativeDiagnosticsEnabled(true)` logs available native details.
It is disabled by default and has no `.properties` key.

- Cosmos point/query responses: `CosmosDiagnostics`.
- DynamoDB point responses: consumed capacity; query responses also include HTTP headers.
- Spanner: no comparable native diagnostics object.

Change-feed and cursor-discovery calls do not support this opt-in.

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
as the requested read consistency for that client. The account configuration and
Azure SDK determine the effective consistency; setting `STRONG` alone does not
establish a strong guarantee on a non-Strong account. Writes are unaffected —
Cosmos DB write durability is independent of the client read consistency setting.

**Supported explicit values** (case-insensitive; surrounding whitespace is ignored):

| Value | Description |
|-------|-------------|
| `STRONG` | Requests linearizable reads of the latest committed item; requires a Strong account for that guarantee |
| `EVENTUAL` | Lowest latency; reads may return stale data |

**Migration:** Explicit `SESSION`, `BOUNDED_STALENESS`, and `CONSISTENT_PREFIX`
overrides are no longer supported. These values fail with `IllegalArgumentException`
at client construction, before native client or credential construction; they are
never silently mapped to another level. The `consistencyLevel` key itself remains
supported. Remove the property to inherit the account default, or explicitly
choose `STRONG` or `EVENTUAL` after reviewing the required guarantees and account
restrictions. Removing an override is not necessarily equivalent to its previous
value: an account default can differ from that override.

This removes SDK selection of Cosmos-specific levels, not the levels from the
Cosmos service. An unset property can still inherit `SESSION`,
`BOUNDED_STALENESS`, or `CONSISTENT_PREFIX`. Account configuration and existing
SDK defaults are unchanged.

> **Note:** Any non-aggregate query without an explicit `ORDER BY` has
> `ORDER BY c.id ASC` appended automatically, including single-partition queries
> (see [Compatibility — Result-set ordering](compatibility.md#result-set-ordering)).
> Aggregate and `GROUP BY` queries are excluded from this default ordering behavior.
> Selecting EVENTUAL consistency reduces per-item read cost but does not eliminate
> the sort-merge RU overhead introduced by this default ordering.

!!! warning "STRONG requires a Strong account; an error is not guaranteed"
    Traditional consistency overrides cannot strengthen the account's default
    consistency. For example, `STRONG` does not provide strong consistency on a
    `SESSION` account. Do not rely on a runtime error to detect this mismatch:
    the Azure Cosmos DB SDK can omit the override and let the read succeed
    without strong consistency. The wrapper does not validate the account's
    consistency setting at construction, and a successful read does not prove
    that Strong was used.

    **Migration:** If strong consistency is required, use a Strong-configured
    account with a supported topology; multiple write regions do not support
    Strong. If the account's existing guarantee is acceptable, remove
    `multiclouddb.connection.consistencyLevel` to inherit that default instead.
    For example, omitting the property on a `SESSION` account retains Session,
    not Strong. Select `EVENTUAL` explicitly only when stale reads are acceptable.

!!! warning "SESSION default and read-your-own-writes (RYOW) guarantees"
    Cosmos DB uses session tokens to guarantee read-your-own-writes (RYOW) when the
    account default is `SESSION`. Overriding reads to `EVENTUAL`
    abandons session guarantees for those requests — subsequent reads may not reflect
    writes made in the same client session. This does **not** produce a runtime error
    (the override is still valid since it is weaker than `SESSION`), making it a silent
    semantic change. To retain an account's `SESSION` default, omit the property.
    Omitting the property does not establish RYOW when the account default itself
    lacks that guarantee.

!!! note "Client-level setting"
    `consistencyLevel` is configured once at client construction as the requested
    policy for reads from that client; the account restrictions above still apply.
    Writes are not affected — Cosmos DB
    ignores consistency overrides on write operations at the service level. To use different
    consistency levels for different reads, create separate `MulticloudDbClient` instances
    with the desired override.

**Example** — use eventual consistency for reads while keeping the account default for everything else:

```properties
multiclouddb.connection.consistencyLevel=EVENTUAL
```

### Consistency across providers

The Cosmos `STRONG` and `EVENTUAL` settings are **not a common SDK selector**.
`OperationOptions` currently has no consistency option. Provider defaults differ;
removing the three explicit Cosmos-specific values does not enforce identical
effective guarantees. A static `strong_consistency` capability describes native
support, not the consistency used by the current request.

| Provider | Current SDK read default | Guarantee and operation/region limits |
|----------|--------------------------|--------------------------------------|
| Cosmos DB | Account default unless an override is applied | Strong item reads require a Strong account. On a non-Strong account, the Azure SDK can omit a requested `STRONG` override and the read can succeed without strong consistency; success is not validation of the guarantee. The service scopes read consistency to one read operation within a logical partition; do not infer a cross-partition or cross-page snapshot. |
| DynamoDB | Eventual on GetItem, Query, Scan, and PartiQL; no `ConsistentRead=true` requested | Native strong reads require explicit selection and are supported on tables and LSIs where available, not GSIs. MREC strong reads can miss writes acknowledged in another region; MRSC strong reads return the latest item across replicas. MRSC has no LSIs and its GSIs remain eventual. Even a strong Scan is not a table snapshot. |
| Spanner | Strong via `singleUse()` | Observes transactions committed before the read starts regardless of serving replica/region. Separate calls/pages do not share a snapshot; that requires a shared read-only transaction. No stale-read option is exposed here. |

Cosmos Session depends on session tokens and does not guarantee visibility of
every other client's latest write. Bounded Staleness and Consistent Prefix are
not global-strong synonyms. The wrapper adds no new local/global tier or
automatic consistency-downgrade logic; Azure SDK handling of an inapplicable
override is described above. Cosmos's newer `ReadConsistencyStrategy` is Direct-only
preview and is unavailable under this SDK's fixed Gateway transport.

Stronger reads also have cost/latency implications: Cosmos Strong reads consume
approximately twice the RU of single-replica weaker reads, and DynamoDB strong
reads consume twice the read capacity of eventual reads. Cosmos account-level
strong replication still affects write latency even when a client relaxes reads.
DynamoDB MRSC requires a supported multi-region deployment and adds cross-region
coordination; Spanner strong reads may require coordination, while native stale
reads can reduce latency but require a deliberate timestamp-bound choice.

See the official [Cosmos guarantees](https://learn.microsoft.com/en-us/azure/cosmos-db/consistency-levels)
and [override/strategy restrictions](https://learn.microsoft.com/en-us/azure/cosmos-db/how-to-manage-consistency),
[DynamoDB consistency](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/HowItWorks.ReadConsistency.html),
[MREC/MRSC](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/V2globaltables_HowItWorks.html),
[Scan isolation](https://docs.aws.amazon.com/amazondynamodb/latest/APIReference/API_Scan.html),
[PartiQL read selection](https://docs.aws.amazon.com/amazondynamodb/latest/APIReference/API_ExecuteStatement.html),
and [Spanner reads](https://docs.cloud.google.com/spanner/docs/reads).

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
| `multiclouddb.connection.changeStream.<collection>` | Per-collection change-stream name override (optional). Defaults to `<collection>_changes`. Provision the stream outside the SDK with `CREATE CHANGE STREAM <name> FOR <collection> OPTIONS (value_capture_type='NEW_ROW')`. Retention settings are also operator-managed; client configuration never emits DDL. See [retention guidance](guide.md#extending-change-feed-history-beyond-24-hours). |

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

Callers that never invoke `changeFeed(...)` can continue CRUD and queries without initializing feed readers. The default does not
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

Provision databases, containers/tables, and any feed infrastructure **outside
the SDK**, before starting the application. Use provider CLIs, native management
SDKs, or infrastructure-as-code, and verify schema and readiness in deployment.
The portable runtime client does not create or alter resources.

See [external provisioning and migration](guide.md#provisioning-resources-outside-the-sdk)
for required schemas and CLI/DDL examples.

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
