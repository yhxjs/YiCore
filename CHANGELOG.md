# Changelog

All notable changes to YiCore are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and releases use [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0] - 2026-12-12

### Added

- First public stable release of YiCore / 奕枢, including the rule runtime, visual console, reusable business components, and HTTP RPC gateway SDK.
- Bilingual setup and architecture documentation, runnable gateway examples, and container release artifacts with SBOMs, signatures, and native architecture verification gates.

### Fixed

- Transaction proxy creation and runtime refresh after environment promotion.
- Component catalog filtering when no category is specified and default values for omitted flow document fields.
- Loop cancellation and deadline tests now trigger control changes after an iteration finishes, with synchronous and asynchronous executor coverage.
- Oversized webhook validation checks remain independent of the runner's validation-message language.
- Temporary MySQL integration-test instances use isolated socket paths on Linux and disable the unused X Protocol listener.
- Fresh CI runners install the gateway SDK before verifying the standalone example, generate dependency inventories in the verified reactor session, and configure ARM64 emulation for release builds.
- Final-image smoke requests enforce a deadline through response-body consumption so a stalled request cannot silently terminate the CLI before cleanup.

### Changed

- CI and container releases run only on pushes of `v*` tags. Branch, pull request, manual, and scheduled Dependabot version-update runs are disabled.
- Build manifests, SDK examples, and setup instructions use version 1.0.0.

## 0.1.0

### Added

- Strict YiCore IR with validation, semantic hashing, execution limits, typed variables, merge policies, and 14 executable node types.
- Immutable chain and script versions, exact publish pointers, reference closure validation, Registry snapshots, and Redis-backed cluster reconciliation.
- Unified debug, HTTP, webhook, asynchronous, callback, local cron, and XXL-JOB execution entry points.
- HTTP RPC gateways with signed requests, action contract validation, revision checks, and bounded replay protection.
- Ordered execution traces, explicit completeness states, metrics queries, idempotency controls, and callback delivery policy.
- Separate Groovy and JavaScript Worker processes with bounded resources, lifecycle limits, and a strict Host protocol.
- Vue 3 operations console with LogicFlow authoring, static validation, publishing, fixed component versions, traces, metrics, and data sources.
- Dependency-free action annotations, a Maven Archetype, a standalone example plugin, and pluggable Job scheduling.
- MySQL 8 schema using `yc_*` objects, optional Redis, Docker Compose, bilingual project entry points, and community governance files.

### Security

- JWT bootstrap authentication, BCrypt password storage, controlled administrator reset, administrator-registered path-free HTTPS callback origins that rely on DNS policy and infrastructure egress controls ([callback security guidance](docs/security_EN.md#callbacks-and-outbound-requests)), bounded diagnostic output, and redacted execution details.
