# Live Cosmos pipeline scripts

These scripts back `azure-pipelines-live-cosmos.yml`.

- `Invoke-LiveCosmosPreflight.ps1` runs before Azure authentication and writes
  the validated Maven argument manifest into the supplied temporary directory.
- `Invoke-LiveCosmosTests.ps1` runs inside the same `AzureCLI@2` task that
  establishes the Workload Identity Federation session. It compiles and
  validates SDK-owned API, SPI, and provider class origins, then executes the
  live suite with `mvn test`, before Maven replaces the audited reactor
  classes with packaged artifacts.
- `Remove-LiveCosmosTestResults.ps1` removes stale test reports before the
  build and fails if cleanup does not complete.
- `Test-LiveCosmosResults.ps1` requires every named live case to pass exactly
  once after Azure DevOps publishes both JUnit reports.
- `LiveCosmos.Common.ps1` contains only shared output filtering and
  Maven/JVM-configuration guards. It performs no authentication or Maven work.

The preflight and test entry points require explicit `-SourceDirectory` and
`-TempDirectory` arguments and fail if the common helper is unavailable. The
report scripts require `-SourceDirectory`.

## Live Cosmos suite

The conformance module's `live-cosmos` Maven profile selects the existing
`LiveCosmosEntraAuthenticationTest#entraAuthenticationPerformsCreateReadDelete`
and `LiveCosmosPointOperationsTest`. The latter runs five existing point CRUD
cases also used by emulator conformance: a missing read returns `NOT_FOUND`,
delete removes an item, delete of a missing item is a no-op, and duplicate
create returns `CONFLICT`. The document-fidelity case checks nested values,
nulls, arrays, and numeric precision, plus Cosmos read metadata and diagnostics.
The pipeline's explicit test inventory in
`LiveCosmos.Common.ps1` drives both Maven selection and result verification.
Default, unit, and emulator builds exclude both live classes. The live profile
replaces the emulator Surefire configuration entirely: it injects neither an
emulator endpoint nor a key. Maven validation requires an explicit
`-Dcosmos.endpoint` HTTPS Cosmos account URI. Preflight, Maven, and the
sentinel all accept mixed-case DNS hostnames.

Both classes check `AZURE_TOKEN_CREDENTIALS=AzureCliCredential`, the live
endpoint, and absence of the emulator key before constructing an endpoint-only
client. Cases use fresh UUIDs; the sentinel also verifies its point-read
payload. Cleanup failures are reported without masking an earlier failure.
The JUnit timeout is 60 seconds per case; the profile bounds each fork lifetime
to 120 seconds. Process termination can prevent cleanup, so fixture operators
must allow for leftover documents.

The fixed, administrator-provisioned fixture contract is database
`multiclouddb-live-ci`, container `sentinel`, partition key `/partitionKey`.
The test does not provision infrastructure and must not target an application
container. The pipeline identity needs Cosmos data-plane metadata and item
create/read/delete permissions scoped to this fixture, not account keys or
resource-provisioning rights.

Use the existing preflight and authenticated runner for pipeline execution.
Selecting the Maven profile alone is not equivalent to their configuration,
source, class-origin, or report checks. A WIF service connection, protected
access to that connection, and a fixed endpoint remain external prerequisites.
Adding the profile does not make an unconfigured pipeline live.

## Azure DevOps PR validation

Pipeline 86 runs a regular OneES job, like the .NET Entra job. It does not
reference an ADO deployment environment. Main and nightly triggers are
unchanged. The YAML sets `pr: none`; the ADO trigger override enables GitHub
comment routing without automatically running PR validation.

Before requesting a PR run, configure checks on the
`multiclouddb-cosmos-live-ci` service connection itself. Authorize only pipeline
86 to use it, grant that pipeline access to OneES, and restrict manual queues
and variable edits to maintainers. Keep `COSMOS_ENDPOINT` fixed with no
queue-time override. Configure an exclusive lock on the connection to serialize
runs. Leave any main-only resource checks in place until a resource-owned
approval or equivalent check is ready to allow
only protected `main` and explicitly reviewed PR revisions targeting `main`.
For the trial, use a service-connection approval with designated maintainers:
approve only after verifying the exact run revision and its changes. This
approval also applies to `main` and nightly runs while it is enabled. A static
`main`-only check will reject PR refs even if an approver signs off. The YAML
condition and PR comment only route or queue work; neither authorizes PR code
to use the live identity.

In pipeline 86's **Triggers → Pull request validation**, override YAML, include
only `main`, and require a team member's comment **On all pull requests**.
This is stricter than .NET's non-team-member policy. Leave fork secrets and
full-access tokens disabled.
For the trial PR, a maintainer with GitHub write access can comment
`/AzurePipelines run multicloud-db-live-tests`. Confirm the run uses the
intended PR revision and that it publishes all six cases, passing without
skips, before merging. If a fork run cannot use WIF with secrets disabled,
leave it blocked rather than enabling fork secrets.

If GitHub comment routing is unavailable, a maintainer can queue pipeline 86
directly against `refs/pull/<number>/merge`. Select the merge ref rather than
the feature branch. Azure DevOps records this as `Manual` and does not provide
the PR target-branch variable. Verify in GitHub that the PR targets `main` and
that the exact queued merge commit is the reviewed revision before approving
workload identity access. This fallback does not verify GitHub comment routing
or change the comment-only PR trigger policy.

## No-auth regression harness

The no-live-auth regression harness requires PowerShell 7.4 or later, Java 17,
Maven 3, and a POSIX environment that provides `/bin/sh` and `chmod` (the
GitHub Actions job uses `ubuntu-latest`). Compile the reactor outputs that the
provider-origin checks inspect, then run the harness from the repository root:

```powershell
mvn -B -pl multiclouddb-conformance -am test-compile -DskipTests
pwsh -File scripts/live-cosmos/tests/Invoke-LiveCosmosRegression.ps1
```

The fixture pins `maven-compiler-plugin` 3.12.1, matching this repository. Its
separate fixture API module models the canonical reactor API output so the
origin checks are exercised without test-output API or SPI shadows. The
harness uses fake Azure CLI authentication and an in-memory test client. It
does not contact Azure or Cosmos DB, although Maven may download dependencies.
It checks the real repository's preflight, Surefire dependency classpath, and
default/emulator exclusions. It verifies that a passing sentinel cannot hide
missing or duplicate point results and runs the real sentinel source against
the in-memory client to exercise payload
verification, cleanup, failure propagation, and pre-client guards. These
simulations do not establish live Azure authentication or data-plane RBAC
correctness.
