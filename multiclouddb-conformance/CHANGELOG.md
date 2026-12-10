# Changelog — multiclouddb-conformance

## [Unreleased]

### Added

- Opt-in `live-cosmos` profile for the Entra-authenticated Cosmos DB smoke test.
  ([PR #146](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/146))

### Changed

- Tests check that `client.capabilities().all()` lists neither `transactions` nor `batch_operations`
  for Cosmos DB, DynamoDB, or Spanner.
  ([PR #164](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/164))
