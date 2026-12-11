# Contributing Guide

[简体中文](CONTRIBUTING.md) · **English**

Thank you for contributing to YiCore. Before submitting code, follow both the [Code of Conduct](CODE_OF_CONDUCT.md) and the [Security Policy](SECURITY.md).

## Development Environment

- JDK 21
- Maven 3.8+
- Node.js 20.19+ and npm 10+
- MySQL 8; Redis 7 is also required for shared login protection or cluster reconciliation
- Local Chrome for end-to-end tests

Verify tool versions from the repository root:

```bash
java -version
mvn -version
node --version
npm --version
```

## Build and Test

GitHub Actions runs CI and releases only on pushes of `v*` version tags. Branch pushes, pull requests, and manual dispatch do not trigger workflows; scheduled Dependabot version updates are disabled. Run the relevant checks locally before contributing.

Run the default backend tests (see the real-backend matrix below for release verification):

```bash
mvn clean test
```

To verify only related Java modules, use Reactor `-pl` and `-am`, for example:

```bash
mvn -pl yicore-engine -am test
```

Run the complete frontend verification:

```bash
cd yicore-ui
npm ci
npm run test:unit -- --run
npm run lint
npm run build
npm run test:e2e
```

The action example is independent of the root Reactor:

```bash
mvn -pl yicore-api -am install -DskipTests
mvn -f examples/demo-action/pom.xml test
```

## Real Backend Integration Tests

Run frontend tests against a real backend with `cd yicore-ui` followed by `npx playwright test --config playwright.real.config.ts`. Set `YICORE_E2E_BACKEND_URL` to an isolated test server (default `http://127.0.0.1:8714`). These tests require an empty dedicated database, a `YICORE_BOOTSTRAP_TOKEN` matching the server, and a registered `demo_sms` test gateway. Do not point them at an existing business environment.

`mvn clean test` skips system-property-gated MySQL and Redis integration tests and the million-row metrics capacity case by default. Skipping does not verify a contract. Record enabled gates and inspect skipped counts in Surefire reports. Releases require the complete real backend matrix, aligned with [CI](.github/workflows/ci.yml) and the [release workflow](.github/workflows/release.yml).

| Gate | Coverage and prerequisites |
| --- | --- |
| `-Dyicore.mysql.it=true` | Controls both local-mysqld and external-MySQL tests; prepare both backends |
| `-Dyicore.mysql.tools=<directory>` | Directory containing `mysql` / `mysqldump`, required for backup and recovery integration checks |
| `-Dyicore.flow.capacity=true` | Visual-flow capacity cases report latency, throughput, heap and trace sizes; see docs/visual-engine-capacity.md |
| `-Dyicore.redis.it=true` | Real Redis tests for caching, Webhook idempotency, and login-failure windows |
| `-Dyicore.metrics.capacity=true` | With the MySQL gate, enables `millionRowHistogramCapacity`; reserve disk space and time for one million rows |

Run these single-line commands from the repository root in Bash or PowerShell. Use dedicated test services and accounts, never a production database. External MySQL tests require permission to create/drop isolated test databases. Every `YOUR_*` value is a placeholder.

### Local mysqld

Engine tests create temporary data directories and start MySQL 8 processes for script first-version insertion, foreign keys, metrics, archives, partition maintenance, published-artifact loading, and SQL data sources. Supply an explicit executable path to avoid Windows `PATH` differences or machine-specific defaults. Some tests skip when mysqld is missing; others fail immediately.

```bash
mvn -pl yicore-engine -am test -Dyicore.mysql.it=true "-Dyicore.test.mysqld=C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe" "-Dtest=ScriptVersionMySqlIntegrationTest,EngineSchemaForeignKeyIntegrationTest,YcMetricsMapperMySqlIntegrationTest,DataArchiveMySqlIntegrationTest,PublishedArtifactLoaderMySqlIntegrationTest,SqlDataSourceMySqlIntegrationTest,ArchivePartitionMaintenanceMySqlIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false
```

On Linux, replace the path with `/usr/sbin/mysqld`. This selects only local-mysqld tests and does not require the external MySQL service on port 33307.

### External MySQL

`DbYcIdempotencyStoreMySqlIntegrationTest`, `AsyncExecutionJobMySqlIntegrationTest`, `ClaimLeaseMySqlIntegrationTest`, and the server Flyway/context-assembly tests connect to external MySQL 8 through `yicore.mysql.url`, `yicore.mysql.user`, and `yicore.mysql.password`. Supply a service-root URL ending in `/`, not an existing business database.

Build the real Worker jar first to prevent `ServerContextAssemblyMySqlIntegrationTest` from skipping due to a missing Worker, then run this group independently:

```bash
mvn -pl yicore-script-worker -am package -DskipTests
mvn -pl yicore-engine,yicore-server -am test -Dyicore.mysql.it=true -Dyicore.mysql.url=jdbc:mysql://127.0.0.1:33307/ -Dyicore.mysql.user=YOUR_MYSQL_TEST_USER -Dyicore.mysql.password=YOUR_MYSQL_TEST_PASSWORD "-Dtest=DbYcIdempotencyStoreMySqlIntegrationTest,AsyncExecutionJobMySqlIntegrationTest,ClaimLeaseMySqlIntegrationTest,FlywayMySqlMigrationIntegrationTest,ServerContextAssemblyMySqlIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false
```

Run the server module’s `VisualDatabaseRecoveryMySqlIntegrationTest` with the same isolated external MySQL and `-Dyicore.mysql.tools=<mysql/mysqldump directory>` for the current-schema backup/restore exercise.

### External Redis

Use a dedicated Redis 7 test instance supporting the logical databases used by the tests, including 14. The complete Redis group currently requires an isolated instance without a password: cache and login tests support `yicore.redis.password`, but the idempotency test currently reads only `yicore.redis.address`. Never use this test configuration in production.

```bash
mvn -pl yicore-engine,yicore-server -am test -Dyicore.redis.it=true -Dyicore.redis.address=redis://127.0.0.1:6379 "-Dtest=RedissonCacheOpsRedisIntegrationTest,RedissonYcIdempotencyStoreRedisIntegrationTest,RedisLoginFailureStoreRedisIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false
```

### Metrics Capacity and the Complete Matrix

Run only the million-row metrics case:

```bash
mvn -pl yicore-engine -am test -Dyicore.mysql.it=true -Dyicore.metrics.capacity=true "-Dyicore.test.mysqld=C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe" "-Dtest=YcMetricsMapperMySqlIntegrationTest#millionRowHistogramCapacity" -Dsurefire.failIfNoSpecifiedTests=false
```

With local mysqld, external MySQL, and Redis ready, use `verify` so Reactor packages the Worker and runs its Failsafe checks before server tests:

```bash
mvn clean verify -Dyicore.mysql.it=true -Dyicore.redis.it=true -Dyicore.metrics.capacity=true "-Dyicore.mysql.tools=C:\Program Files\MySQL\MySQL Server 8.0\bin" "-Dyicore.test.mysqld=C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe" -Dyicore.mysql.url=jdbc:mysql://127.0.0.1:33307/ -Dyicore.mysql.user=YOUR_MYSQL_TEST_USER -Dyicore.mysql.password=YOUR_MYSQL_TEST_PASSWORD -Dyicore.redis.address=redis://127.0.0.1:6379
```

Run `node scripts/verify-no-local-secrets.mjs` from the root to check publication content. It inspects `.env` and candidate publication files for credential assignments, known token prefixes, private-key PEM/containers, and credential-bearing URIs. It is heuristic, does not scan Git history, and cannot guarantee detection of every secret. Preserve local data and private keys while keeping them outside publication content and Docker build contexts; publication does not require deleting local resources.

## Code and Naming

- Java uses the `com.yicore.*` package. Platform objects use the `Yc` prefix, and database objects use the `yc_` prefix.
- Runtime, Registry, Script Host, Worker, and shared SPI types use explicit domain names.
- LogicFlow keeps its official package names, types, local variables, and `lf-*` style identifiers.
- Configuration belongs in the `yicore.*` namespace. Never commit passwords, tokens, private keys, or a production `.env` file.
- Add or update relevant tests when behavior changes. Do not weaken assertions to hide implementation problems.
- When changing public behavior, configuration, an SPI, or a command, update the corresponding Chinese and English documentation together.

See [Engineering and Open Source Standards](docs/project-standards_EN.md) for detailed repository requirements.

## Pull Requests

A pull request should include:

1. The problem context and expected behavior.
2. The implementation scope and contracts that explicitly remain unchanged.
3. The verification commands actually run and their results.
4. Contract impact on the database, APIs, configuration, or dependencies.
5. Screenshots or recordings for UI changes, including desktop and mobile viewport verification.
6. Security, privacy, and resource-consumption impact.

Keep changes focused and exclude unrelated formatting or refactoring. Do not place vulnerabilities in a public issue or pull request. Report them privately according to [SECURITY.md](SECURITY.md).

## License

Contributed code and documentation are licensed under the repository [MIT License](LICENSE).
