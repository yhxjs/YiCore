<div align="center">

<img src="yicore-ui/public/yicore-mark.png" alt="YiCore" width="76" />

# YiCore / 奕枢

[简体中文](README.md) · **English**

**A visual rule and component orchestration platform for development and business teams**

[![License: MIT](https://img.shields.io/badge/license-MIT-green.svg)](LICENSE)
[![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Vue 3](https://img.shields.io/badge/Vue-3-42b883?logo=vuedotjs&logoColor=white)](https://vuejs.org/)

[Quick Start](#quick-start) · [Capabilities](#capabilities) · [Architecture](#architecture) · [Documentation](#documentation) · [Contributing](#contributing)

<a href="artifacts/yicore-15s-promo.mp4"><img src="artifacts/yicore-promo-poster.png" alt="YiCore 15-second brand promotional video" width="800" /></a>

[Watch the 15-second promotional video](artifacts/yicore-15s-promo.mp4)

</div>

## Capabilities

YiCore targets real-time business requests and bounded small-batch processing. A visual canvas configures data retrieval, cleanup, field mapping, and conditional routing. Developers can publish workflow fragments as components with public input and output contracts for authorized reuse. The server validates business documents and compiles them to execution IR; published versions remain independent of drafts. The backend uses Spring Boot 4 / Spring Framework 7; the frontend uses Vue 3 / LogicFlow.

| Capability | Description |
| --- | --- |
| Users and permissions | Users, roles, menus, resource grants, immediate revocation, and audit |
| Visual authoring | Field forms, mapping, cleanup, component lists and loops, branches, and sample runs |
| Multiple data sources | HTTP, independent MySQL connections, and static JSON with versioned operations |
| Business components | Extract workflow fragments, publish public contracts, pin versions, and review upgrade impact |
| Immutable publishing | Validation, regression gates, exact dependencies, development → test → production promotion, and environment rollback |
| Unified execution | Debugging, business APIs, webhooks, callbacks, and scheduling share an execution facade and budgets |
| Script workers | Run Groovy / JavaScript in separate processes with bounded heap, environment, directories, and lifetime |
| Traces and extensions | Ordered events, `traceId`, completeness status, business gateway HTTP RPC, and Job SPI |

The project focuses on rule and component orchestration. It does not include human approvals, task inboxes, organization modeling, or long-running BPM workflows.

## Quick Start

Local source setup requires **JDK 21, Node.js 20.19+, npm 10+, and MySQL 8**. Use the included Maven Wrapper. Builds and the Server use JDK 21; the separate JavaScript Worker also requires **GraalVM Community 25.6.5.1 (JDK 25.0.5.1)**, or a runtime providing a JVMCI compiler compatible with GraalJS 25.6.5.1.

The full installation, build, and test verification used **Node.js 24**. For Docker Compose, follow the [Quick Start guide](docs/quickstart_EN.md#docker-compose); the image includes the Worker runtime.

### 1. Database and Environment

Create an empty database. Flyway creates the schema when the Server first starts:

```bash
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS yicore DEFAULT CHARSET utf8mb4 COLLATE utf8mb4_unicode_ci;"
```

Set the following environment variables in the shell / IDE that starts the backend. Running the JVM directly **does not load** the Compose `.env` file.

| Variable | Local configuration |
| --- | --- |
| `YICORE_DB_URL` | `jdbc:mysql://localhost:3306/yicore?useUnicode=true&characterEncoding=utf8&serverTimezone=GMT%2B8` |
| `YICORE_DB_USER` | A local account with access to this database; default: `yicore` |
| `YICORE_DB_PASSWORD` | The actual password for that account |
| `YICORE_JWT_SECRET` | Generate with a separate invocation of `openssl rand -hex 32` |
| `YICORE_BOOTSTRAP_TOKEN` | Generate with another independent invocation of `openssl rand -hex 32` |

Async execution payloads, encrypted callbacks, and interaction private keys use `YICORE_INTERACTION_MASTER_KEY`; data source connection configuration uses `YICORE_DATASOURCE_MASTER_KEY`. Generate each key independently with `openssl rand -base64 32`; each must decode to 32 bytes. The application can start with them blank, but operations that depend on a missing key fail closed. Back up keys offline and do not replace them casually after storing ciphertext. Keep real credentials out of command-line arguments and the repository.

### 2. Build and Start the Backend

Run from the repository root, replacing the placeholder with the absolute path to GraalVM `java` / `java.exe`:

```bash
./mvnw -pl yicore-server,yicore-script-worker -am package -DskipTests
java -jar yicore-server/target/yicore-server-1.0.0.jar "--yicore.runtime.worker-java-executable=YOUR_GRAALVM_JAVA_EXECUTABLE"
```

In PowerShell, replace `./mvnw` with `.\mvnw.cmd`. The default Worker JAR is `yicore-script-worker/target/yicore-script-worker.jar`. Single-instance defaults disable Redis, cluster synchronization, with the scheduling provider set to `none`.

### 3. Start the Console

In another terminal, run:

```bash
cd yicore-ui
npm ci
npm run dev
```

Open <http://localhost:8521>, enter `YICORE_BOOTSTRAP_TOKEN` to create the administrator, and sign in. The API runs at <http://localhost:8714>; the development server proxies `/api`.

1. Configure users, roles, and resource permissions; prepare data operations and reusable components.
2. Create a business flow with input/output fields, steps, and connections; save, preview, and validate the draft.
3. Publish the version, run it through the development debug entry, and inspect its execution trace.
4. To use it in test or production, promote the same release package through development → test → production from the flow's environment dialog. Configure target environment connection mappings first when the flow's data operations use connections.

Authoring guides cover [users and permissions](docs/user-access-management.md), [business flows](docs/business-flow-authoring.md), [business components](docs/business-components.md), and [data connections and operations](docs/data-connections-and-operations.md) (Chinese). Start the first deployment with an empty database; see [publishing and execution identities](docs/visual-engine-governance.md) (Chinese) for environment and authorization details.

See [Quick Start](docs/quickstart_EN.md) for Docker Compose, complete configuration, and troubleshooting. OpenAPI is disabled by default; enable it locally as described in [HTTP API](docs/api_EN.md), then open `/swagger-ui/index.html`.

## Architecture

```mermaid
flowchart LR
    UI["Vue / LogicFlow"] --> Server["yicore-server<br/>HTTP assembly"]
    Server --> Engine["yicore-engine<br/>Authoring / Publishing / Registry"]
    Engine --> Runtime["yicore-runtime<br/>Compile / Execute / Trace"]
    Engine --> Host["yicore-script-host"]
    Host --> Worker["yicore-script-worker<br/>Groovy / JavaScript"]
    Engine --> DB[("MySQL 8<br/>Authoritative state")]
    Engine -.-> Redis[("Redis 7<br/>Optional cache / shared budgets / idempotency / reconciliation")]
    Plugins["Business gateway HTTP RPC / Job SPI"] --> Engine
```

Publishing pins exact versions and their reference closure into a release package and updates the development deployment. Test and production use the same package through promotion. The Registry refreshes execution snapshots after the transaction commits; draft edits do not change deployed execution. MySQL is authoritative for deployment state; Redis can provide caching, shared login-protection budgets, synchronous Webhook idempotency state, and Registry reconciliation signals. See [Architecture](docs/architecture_EN.md) for module responsibilities, dependencies, and persistence boundaries, and [IR Model](docs/ir-model_EN.md) for node semantics.

## Development and Verification

```bash
# Repository root: default Java tests
./mvnw clean test

# Frontend
cd yicore-ui
npm ci
npm run test:unit -- --run
npm run lint
npm run build
npm run test:e2e
```

`npm run lint` performs TypeScript checking; the build also checks type safety and bundle budgets. Default Java tests do not enable MySQL / Redis integration or capacity gates. Full verification needs independent MySQL 8 and Redis 7 instances and the Worker runtime, with `yicore.mysql.it`, `yicore.redis.it`, `yicore.metrics.capacity`, and `yicore.flow.capacity` explicitly enabled. Browser tests require Chrome; real-backend smoke tests also need a running Server. See [Contributing](CONTRIBUTING_EN.md) for full commands and the [CI configuration](.github/workflows/ci.yml) for automation steps.

## Security and Operations

- The console is intended for trusted administrators and uses HttpOnly cookies for browser authentication. Use HTTPS in production and keep Swagger disabled.
- `PROCESS` Workers provide process isolation and resource constraints, not an operating-system sandbox against arbitrary malicious code. See the [Security guide](docs/security_EN.md) for boundaries and deployment requirements.
- Execution data may contain business fields. Restrict access and avoid unnecessary personal information. Archive partitions are retained permanently by default; a positive retention setting deletes expired partitions. See the [Data Retention Runbook](docs/data-retention-runbook_EN.md).
- See [Observability](docs/observability_EN.md) for metrics and alerts, and the [Data Retention Runbook](docs/data-retention-runbook_EN.md#capacity-backup-and-restore-drills) for backup and recovery.

## Documentation

| Topic | Chinese | English |
| --- | --- | --- |
| Quick Start | [中文](docs/quickstart.md) | [English](docs/quickstart_EN.md) |
| HTTP API | [中文](docs/api.md) | [English](docs/api_EN.md) |
| Architecture | [中文](docs/architecture.md) | [English](docs/architecture_EN.md) |
| IR Model | [中文](docs/ir-model.md) | [English](docs/ir-model_EN.md) |
| Configuration | [中文](docs/configuration.md) | [English](docs/configuration_EN.md) |
| Security | [中文](docs/security.md) | [English](docs/security_EN.md) |
| Observability | [中文](docs/observability.md) | [English](docs/observability_EN.md) |
| Data Retention and Archive | [中文](docs/data-retention-runbook.md) | [English](docs/data-retention-runbook_EN.md) |
| Deployment Verification and Rollback | [中文](docs/deployment-verification-and-rollback.md) | [English](docs/deployment-verification-and-rollback_EN.md) |
| Business gateways | [中文](docs/spi-action-plugin.md) | [English](docs/spi-action-plugin_EN.md) |
| Job Scheduler SPI | [中文](docs/spi-job-scheduler.md) | [English](docs/spi-job-scheduler_EN.md) |
| Engineering and Open Source Standards | [中文](docs/project-standards.md) | [English](docs/project-standards_EN.md) |
| Examples | [中文](examples/README.md) | [English](examples/README_EN.md) |

## Contributing

Read [Contributing](CONTRIBUTING_EN.md) and the [Code of Conduct](CODE_OF_CONDUCT.md) before contributing. See [Support](SUPPORT.md) for usage and deployment questions, and the [Changelog](CHANGELOG.md) for version changes.

The official repository is [yhxjs/YiCore](https://github.com/yhxjs/YiCore). Use [Issues](https://github.com/yhxjs/YiCore/issues) for usage questions and feature requests. Private vulnerability reporting is not yet enabled. Follow the [Security Policy](SECURITY.md) and report vulnerabilities only through a private channel confirmed by the maintainers; do not disclose vulnerability details publicly.

## License

YiCore is available under the [MIT License](LICENSE).
