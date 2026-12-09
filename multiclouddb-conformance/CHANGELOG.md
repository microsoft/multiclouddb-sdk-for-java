# Changelog — multiclouddb-conformance

## [Unreleased]

### Added

- Opt-in `live-cosmos` profile for the Entra-authenticated Cosmos DB smoke test.
  ([PR #146](https://github.com/microsoft/multiclouddb-sdk-for-java/pull/146))

### Changed

- Check the exact capability names declared by each built-in provider, including
  that `transactions` and `batch_operations` are absent rather than declared unsupported.
  ([#147](https://github.com/microsoft/multiclouddb-sdk-for-java/issues/147))
