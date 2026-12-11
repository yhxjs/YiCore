# YiCore Quick Start

[Simplified Chinese](quickstart.md) · **English**

## Requirements

- JDK 21 and Maven 3.8+
- Local `PROCESS` script Workers use GraalVM Community 25.6.5.1 (JDK 25.0.5.1) or an equivalent runtime with a JVMCI compiler compatible with GraalJS 25.6.5.1; the Compose image already provides it
- Node.js 20.19+ and npm 10+
- Docker Compose, or a local MySQL 8 instance
- Local end-to-end tests require Chrome

Confirm that the build environment's `java -version` and `mvn -version` use JDK 21. Configure the Worker JVM separately; the JDK 21 build requirement does not define the JavaScript Worker's runtime requirements.

## Docker Compose

```bash
test -f .env || cp .env.example .env
```

Edit `.env` and generate a separate `openssl rand -hex 32` value for each of `YICORE_DB_ROOT_PASSWORD`, `YICORE_DB_PASSWORD`, `YICORE_REDIS_PASSWORD`, `YICORE_JWT_SECRET`, and `YICORE_BOOTSTRAP_TOKEN`. These five values are required; `docker compose up` refuses to start when they are blank.

This Bash command copies the template only when `.env` is absent, preserving existing local configuration. In PowerShell, use `if (-not (Test-Path -LiteralPath .env)) { Copy-Item -LiteralPath .env.example -Destination .env }`. Never publish real credentials to the repository.

Generate `YICORE_INTERACTION_MASTER_KEY` and `YICORE_DATASOURCE_MASTER_KEY` with separate `openssl rand -base64 32` calls so each AES master key decodes to 32 bytes, then start:

```bash
mvn -pl yicore-server,yicore-script-worker -am package -DskipTests
docker compose up -d --build
docker compose ps
```

MySQL creates only the empty `yicore` database. On the first Server startup,
`yicore-server/src/main/resources/db/migration/V1__current_schema.sql` creates the schema, indexes, partitions, and permission seeds.

Use an empty database and volume for the initial deployment.

Open <http://localhost:8521> and create the administrator, supplying the deployment's `YICORE_BOOTSTRAP_TOKEN` on the initialization page. The API is available at <http://localhost:8714>, and the OpenAPI UI is available at <http://localhost:8714/swagger-ui/index.html> (disabled by default; set `YICORE_SWAGGER_ENABLED=true`, recommended for local development only).

To inspect logs or stop the environment:

```bash
docker compose logs -f yicore-server
docker compose down
```

`docker compose down` preserves the MySQL and finalization-journal volumes. Remove either volume separately only after confirming its data can be deleted; do not remove `finalization-data` while any finalization is pending.

## Local Development

Create an empty database. Flyway V1 creates the schema on the first Server startup:

```bash
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS yicore DEFAULT CHARSET utf8mb4 COLLATE utf8mb4_unicode_ci;"
```

Running the JVM directly does not automatically load Compose's `.env`. Inject `YICORE_DB_PASSWORD`, `YICORE_JWT_SECRET`, and `YICORE_BOOTSTRAP_TOKEN` into the current shell/IDE environment first. Use separate `openssl rand -hex 32` results for JWT and bootstrap credentials. Async execution payloads, encrypted callbacks, and interaction private keys require `YICORE_INTERACTION_MASTER_KEY`; saving data source connection configuration requires `YICORE_DATASOURCE_MASTER_KEY`. Generate each key independently with `openssl rand -base64 32`; each must decode to 32 bytes. The application can start without them, but dependent operations fail closed. The default database user is `yicore`; set `YICORE_DB_USER` for another account, and override `YICORE_DB_URL` for another database address. Keep credentials out of process arguments and the repository.

Build and start the backend (multiline continuations below use Bash; write the `java` command on one line in PowerShell):

Replace `YOUR_GRAALVM_JAVA_EXECUTABLE` with the absolute path to GraalVM's `java`/`java.exe`, keeping the quotes for paths containing spaces. The Server still starts with the build environment's JDK 21; `yicore.runtime.worker-java-executable` selects a separate JVM for both Worker languages. See [Worker Configuration](configuration_EN.md).

```bash
mvn -pl yicore-server,yicore-script-worker -am package -DskipTests
java -jar yicore-server/target/yicore-server-1.0.0.jar \
  "--yicore.runtime.worker-java-executable=YOUR_GRAALVM_JAVA_EXECUTABLE" \
  --yicore.redis.enabled=false \
  --yicore.registry.cluster-sync.enabled=false \
  --yicore.job.provider=none
```

The default Worker path is `yicore-script-worker/target/yicore-script-worker.jar`, so start the backend from the repository root. You can also set `yicore.runtime.worker-jar` to an absolute path.

When MySQL finalization fails, results are first stored in `yicore.execution.finalization-journal-dir` (locally `./data/finalization`) and written back automatically after recovery. Containers use the persistent `finalization-data` volume. Other deployments must mount a writable private directory for each instance that survives restarts, and restrict access to that directory and its backups. If finalization retries keep alerting, restore the database before inspecting pending journal records; never clear them directly.

Start the frontend:

```bash
cd yicore-ui
npm ci
npm run dev
```

The development server is available at <http://localhost:8521>. Its API proxy is configured in `yicore-ui/vite.config.ts`.

## Worker Container Isolation (Optional)

By default `yicore.runtime.worker-mode=PROCESS`: each script Worker is a separate JVM process with a heap cap (`yicore.runtime.worker-max-heap-mb`, default 128) and an environment variable allowlist (`yicore.runtime.worker-environment-allowlist`). Production deployments can set `yicore.runtime.worker-mode` to `CONTAINER` for container-level isolation; the default limits are 256 MiB of memory, 1.0 CPU, 64 PIDs, and 16 MiB of tmpfs (see the `RuntimePlatformProperties` defaults, adjustable through `yicore.runtime.container-*`). This mode requires a container runtime on the host; the repository ships no container launcher, so a custom `WorkerLauncher` bean must be provided or startup fails (`CONTAINER mode requires a WorkerLauncher implementation`).

In PROCESS mode script timeouts rely on a host-side kill, and a script occupies one full CPU core until the timeout fires. Keep the per-host Worker count at or below the CPU core count, or switch to container mode for CPU quota enforcement.

## First Execution

1. Initialize the administrator and sign in.
2. Create a business flow and configure its input/output fields, steps, and connections.
3. Save the draft and pass static validation.
4. Publish the exact version; this creates an immutable release package and deploys it to development.
5. Open the debug page from the flow list and execute the development deployment.
6. On the trace page, verify the chain version, compiled hash, `traceId`, completeness status, and event order.
7. For test or production execution, promote the same package through development → test → production in the flow's environment dialog. Configure the target environment connection mappings first when the flow's data operations use connections.

Draft edits do not change deployed execution. Publishing again updates only development; test and production change through promotion or rollback to their own deployment history. Consumers and scheduled jobs execute in their configured logical environment. See [publishing governance](visual-engine-governance.md#逻辑环境与晋级) (Chinese).

Debug requests wait 630 seconds, covering the maximum 600-second execution budget and finalization; the built-in nginx Engine proxy waits 660 seconds. External proxies should cover this wait budget too.
The client generates a searchable `traceId` before execution, solely for correlation. Network or proxy timeouts display an unknown outcome because the original execution may continue; inspect its trace before choosing to run it again.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| Backend cannot connect to the database | JDBC URL, user, password, MySQL 8 time zone, and character set |
| Script Worker does not start | Worker GraalVM/JVMCI runtime, `yicore.runtime.worker-java-executable`, Worker jar path, and temporary-directory permissions |
| Published state differs across instances | Redis connection and `yicore.registry.cluster-sync.enabled=true` |
| Frontend API requests fail | Backend port 8714, Vite/nginx proxy, and JWT sign-in state |
| E2E cannot find a browser | Chrome is installed and Playwright can use `channel: chrome` |

See [Configuration](configuration_EN.md), [HTTP API](api_EN.md) for business-flow authoring requests, [IR Model](ir-model_EN.md) for the server-generated execution format, and [Security](security_EN.md) for more detail. For production Release images, follow [Deployment Verification and Rollback](deployment-verification-and-rollback_EN.md) to verify immutable digests, signatures, and attestations and to capture rollback digests first.
