# YiCore Engineering and Open Source Standards

[Simplified Chinese](project-standards.md) · **English**

## Project Boundaries

YiCore is an independent, general-purpose rule and component orchestration project. Source code, configuration, data structures, tests, examples, and documentation collectively define the currently supported product contract. Every concept has one canonical name and one canonical representation.

FlowDocument is the authoritative authoring model; YiCore IR is compiled on the server. Validation, publishing, the Registry, and execution share the same strict IR semantics. Production execution always enters the YiCore Runtime. Explicit domain contracts must define node semantics, publishing rules, execution results, trace ordering, and script-isolation boundaries.

## Naming

- Engine persistence objects, DTOs, VOs, Mappers, Services, Controllers, and frontend API types that carry platform identity use the `Yc` prefix.
- Runtime, Registry, Script Host, Worker, and shared SPI types use complete and explicit domain names.
- YiCore-owned database tables use the `yc_` prefix. Indexes, unique keys, foreign keys, and check constraints use the same prefix.
- Redis keys use the `yc:` namespace, segmented by domain, resource, and identifier.
- Configuration uses the `yicore.*` namespace. HTTP endpoints use `/api/engine/**`, `/api/auth/**`, or an integration entry point explicitly documented by the project.
- File names, test fixtures, test data, and examples use stable domain names and never implementation-batch or task numbers.
- LogicFlow is the canvas implementation dependency. Its public package names, type names, and style conventions follow the upstream API.

## Data and APIs

- Chains, scripts, versions, execution records, execution events, data sources, and reference indexes are persisted in `yc_*` tables.
- Chain and script main records point to exact versions of the same resource through composite foreign keys. Initialization SQL creates the complete structure and constraints directly.
- HTTP responses, JSON fields, the IR schema, database objects, and Redis keys each have one supported format.
- Support only current protocols and data structures, without obsolete endpoint aliases, alternate payload formats, or migration branches for existing data.
- Paginated API results consistently use `list`, `total`, `current`, `size`, and `pages`.
- A public contract change must update source, schemas, callers, tests, examples, and documentation together.

## Code Standards

- Module dependencies follow the direction defined in [Architecture](architecture_EN.md). Cross-module capabilities are accessed through public APIs or SPIs.
- Production code retains only real call paths. Remove unused implementations, duplicate factories, alias interfaces, and obsolete configuration.
- A shared abstraction must serve multiple real scenarios. Prefer a direct, readable implementation for a single scenario.
- Comments explain constraints, reasons, and non-obvious behavior. Remove comments that restate code or recount fixes; retain license notices.
- Errors must not silently degrade into success. Do not weaken response semantics or assertion strength to make tests pass.
- Keep third-party dependencies necessary and minimal. Evaluate the license, maintenance status, size, and security risk of every new dependency.
- Generated directories and third-party dependency directories must not be committed as first-party source or included in repository-independence scans.

## Test Standards

- Organize tests by feature and include defect scenarios in the relevant suite. Parameterize equivalent inputs; do not keep separate regression suites or comparisons against removed implementations.
- Remove duplicate coverage and tests that only preserve a particular refactor's file names, decomposition, or line counts. Retain behavior, security, and API contract assertions.
- Unit tests cover domain rules, boundaries, and failure semantics. Test names use stable business language.
- Integration tests cover schemas, composite foreign keys, the Spring Bean graph, persistence models, script Workers, and execution traces.
- Frontend tests cover component behavior, type contracts, production builds, and critical user flows across desktop and mobile viewports.
- `ProjectIndependenceTest` scans first-party source, tests, SQL, configuration, manifests, examples, and public documentation for project identity and namespace violations.
- Test fixtures must express real model constraints and must not require additional production interfaces merely to simplify tests.

## Documentation Standards

- Design documents describe the final design without implementation plans, progress reports, revision history, or calendar dates.
- `README.md` is the default Simplified Chinese entry point. `README_EN.md` is its structurally equivalent English entry point. Both cover positioning, core capabilities, an architecture overview, quick start, and documentation navigation.
- User-facing Chinese documentation uses stable default file names. English mirrors use the `_EN.md` suffix in the same directory. Every pair includes a language switch and keeps commands, configuration, and links synchronized.
- `docs/architecture.md` documents module boundaries, publishing and execution, the Registry, script isolation, and the data model.
- `docs/quickstart.md` and `docs/configuration.md` provide executable deployment steps, properties, defaults, and troubleshooting.
- `docs/api.md` and `docs/api_EN.md` define HTTP contracts and examples for authentication, FlowDocument business-flow authoring, publishing, debugging, traces, and encrypted Webhooks.
- `docs/ir-model.md`, `docs/spi-action-plugin.md`, and `docs/spi-job-scheduler.md` define model and extension contracts.
- `docs/security.md` and the root `SECURITY.md` cover runtime security and vulnerability disclosure, respectively.
- `CHANGELOG.md` records user-visible capabilities in formal releases.
- Documentation commands, paths, property names, and links must be verifiable against the current repository.

## Open Source Governance

- The project uses the MIT License. Project metadata remains consistent across POMs, READMEs, and release artifacts.
- GitHub provides bug-report, feature-request, and configurable issue templates and a pull request template. CI and releases run only on `v*` tag pushes. Scheduled Dependabot version updates are disabled; dependency audits remain part of tag verification.
- Security issues follow `SECURITY.md` through a private channel confirmed by the maintainers. Until one is determined, do not publish an assumed contact or disclose vulnerability details in public issues.
- `CONTRIBUTING.md` and `CONTRIBUTING_EN.md` maintain the development environment, test matrix, code and documentation conventions, and pull request requirements.
- Maintainer details, `CODEOWNERS`, and contact channels are published only when real owners exist.
- Releases follow Semantic Versioning. Version changes update build manifests and `CHANGELOG.md` together.

## Quality Gates

1. The Java 21 root Reactor passes a clean test run, and the module dependency tree complies with architecture boundaries.
2. Frontend unit tests, type checking, the production build, and Playwright tests for both viewports pass.
3. First-party platform types, file names, and references comply with `Yc` naming, and database objects and Redis keys use their required namespaces.
4. Automated checks cover schemas, composite foreign keys, IR, publishing, execution, and script-isolation contracts.
5. First-party source, tests, SQL, configuration, manifests, examples, and public documentation pass repository-independence scanning.
6. README and documentation links resolve, and example commands match current modules, configuration, and scripts.
7. Dependency auditing finds no known high-risk vulnerabilities, and open source governance files are complete and actionable.
8. Releases enable `yicore.mysql.it`, `yicore.redis.it`, and `yicore.metrics.capacity`, prepare local mysqld, external MySQL, and Redis, and inspect Surefire reports. Default skipped results cannot replace real backend verification; see [Contributing](../CONTRIBUTING_EN.md) for independent commands.
9. Run `node scripts/verify-no-local-secrets.mjs` on candidate publication content and manually review configuration, archives, keys, and release manifests. The heuristic scanner neither scans Git history nor detects every secret. Exclude `.tmp`, `dist-*`, `test-results-*`, and local process-tracking files from publication and Docker contexts; preserve local data and private keys outside publication boundaries.
