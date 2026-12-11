# YiCore Configuration Reference

[Simplified Chinese](configuration.md) · **English**

YiCore uses Spring Boot relaxed binding, so YAML keys can be converted to uppercase underscore-separated environment variables. The repository `application.yml` targets local development. Production deployments must explicitly override credentials and security switches.

## Service and Identity

| Property | Repository Default | Description |
| --- | --- | --- |
| `server.port` | `8714` | HTTP port |
| `server.forward-headers-strategy` | `none` | Preserve the original peer; keep `none` so Spring does not trust forwarding headers before proxy validation |
| `yicore.security.trusted-proxies` | Empty | Trusted proxy CIDRs via `YICORE_TRUSTED_PROXIES`; Compose defaults to `172.16.0.0/12`; narrow this to actual proxies in production |
| `yicore.security.login-protection.max-failures` | `5` | Failure threshold for each account/address, valid device, or session scope; blocks that scope |
| `yicore.security.login-protection.window-minutes` | `15` | Fixed window in minutes for account and scope failure counters |
| `yicore.security.login-protection.account-lock-failures` | `100` | Aggregate failures temporarily block all new logins for the account; existing JWTs remain valid; wait for expiry or use the unlock procedure below |
| `yicore.security.login-protection.source-max-requests` | `30` | Password-check requests per source window, counting success and failure; `YICORE_LOGIN_SOURCE_MAX_REQUESTS` |
| `yicore.security.login-protection.source-window-seconds` | `60` | Fixed source request window in seconds; `YICORE_LOGIN_SOURCE_WINDOW_SECONDS` |
| `yicore.security.login-protection.max-concurrent` | `4` | Maximum simultaneous password-check requests per instance; excess returns uniform HTTP 429 immediately without queueing; `YICORE_LOGIN_MAX_CONCURRENT` |
| `spring.datasource.url` | Local `yicore` MySQL | JDBC URL |
| `spring.datasource.username` | `yicore` | Database user |
| `spring.datasource.password` | No default | Must be provided through `YICORE_DB_PASSWORD` |
| `yicore.security.jwt-secret` | No default | Must be provided through `YICORE_JWT_SECRET` |
| `yicore.security.jwt-expire-ms` | `86400000` (24 hours) | JWT and session cookie lifetime in milliseconds, 1 ms–30 days; override with `YICORE_JWT_EXPIRE_MS`, also supported by Compose |
| `spring.lifecycle.timeout-per-shutdown-phase` | `40s` | Graceful shutdown timeout; override with `YICORE_SHUTDOWN_TIMEOUT`, which must cover the executor/callback shutdown-grace-ms (default 30s) |
| `yicore.security.allow-reset-admin` | `false` | Admin reset is disabled unless explicitly enabled for maintenance |
| `yicore.security.allow-login-protection-unlock` | `false` | One-shot login-protection unlock is disabled unless temporarily enabled after all valid admin JWTs are lost |
| `yicore.redis.enabled` | `false` | Enables Redisson cache, shared login-protection budgets, synchronous Webhook idempotency storage, and Registry reconciliation; idempotency uses MySQL when disabled |
| `yicore.redis.address` | `redis://127.0.0.1:6379` | Redis address |

Browser clicks, pointer movement/dragging, typing and wheel scrolling call `POST /api/auth/refresh`, at most once every five minutes per tab. After validating that the existing session is unexpired, unrevoked and belongs to an enabled account, the server issues a JWT and HttpOnly cookie valid for another 24 hours (or the configured lifetime), without returning the token in the response body. Permission polling, hidden tabs and idle pages do not renew sessions. Without further activity, the session expires after its last successful renewal. Logout, password changes and account disablement still invalidate sessions; renewal preserves `token_version`. Transient failures are retried only on later activity, at least one minute apart; expired sessions require login again. Custom lifetimes should exceed the frontend's five-minute renewal interval.

The one-shot login-protection unlock is controlled by `YICORE_ALLOW_LOGIN_PROTECTION_UNLOCK`. A reason is required and must contain only a ticket or incident identifier, never a password, token, or other secret. Stop the normal instance, then run:

```text
java -jar yicore-server.jar \
  --yicore-unlock-login=admin \
  --yicore-unlock-login-reason=INC-EXAMPLE \
  --yicore.security.allow-login-protection-unlock=true
```

The command exits 0 after rotating that administrator's login-protection generation. A disabled switch, invalid arguments, inactive account, or storage failure produces a failure audit and exits 1 without continuing Web startup. Restore the switch to `false` immediately afterward.

Compose binds server port 8714 to loopback; external access should use the bundled nginx (8521). `server.forward-headers-strategy: none` preserves the TCP peer. `X-Forwarded-For` is read only when that peer belongs to `yicore.security.trusted-proxies`, walking right to left past trusted proxies to the first untrusted address. Standard `Forwarded` is ignored. Untrusted peers cannot change the source or protocol via forwarding headers; a trusted peer's single `X-Forwarded-Proto: https` restores HTTPS semantics consistently for issuing, logging out, and clearing invalid session cookies. Production TLS deployments must still set `YICORE_COOKIE_SECURE=true` explicitly.

The bundled nginx assumes a single public entry proxy: it overwrites XFF with its connection source and the protocol with its own scheme, and clears client-supplied `Forwarded`, `X-Forwarded-Host`, `X-Forwarded-Port`, and `X-Forwarded-Prefix`. External proxy chains can send a sanitized full XFF chain to the backend with narrowly configured trusted CIDRs for each hop. If another proxy sits before the bundled nginx, configure `set_real_ip_from`, `real_ip_header`, and `real_ip_recursive` to trust only those actual outer proxies and restore the client in `$remote_addr`. When TLS terminates at an outer proxy, keep Secure cookies explicitly enabled rather than forwarding untrusted protocol headers.

Source request budgets are independent of account failure protection. Changing usernames, successful logins, and account unlocks do not reset a source window; expiry restores access. Redis mode uses the existing atomic counters and TTL to share source budgets across instances. Without Redis, bounded counters apply only to the local JVM. Password-check concurrency is always per instance, and permits are released after success, authentication failure, or service exceptions. All three resource settings must be positive or startup fails; size them for actual CPU capacity and administrator traffic.

Self-service password changes (`POST /api/auth/password`) share the instance's `max-concurrent` password-computation permits with login. A separate authenticated-user-ID budget allows `max-failures` attempts per `window-minutes` window (5 attempts / 15 minutes by default). This budget is independent of login failure counters and unlock generations; success, incorrect passwords, and capacity rejection do not reset it. Redis mode shares the budget across instances. Administrator user creation and password resets share a separate actor-ID budget using `source-max-requests` / `source-window-seconds` (30 attempts / 60 seconds by default); changing the target account does not reset it. Password computations finish before the management write transaction. The short transaction reauthorizes the actor and rechecks account state so revocation or concurrent changes during computation cannot be overwritten.

## Interaction and Data Source Master Keys

`YICORE_INTERACTION_MASTER_KEY` and `YICORE_DATASOURCE_MASTER_KEY` are two independent, non-interchangeable AES-256-GCM master keys (each a Base64-encoded 32-byte value):

- The interaction master key encrypts durable execution payloads, encrypted callback envelopes, and interaction key material.
- The data source master key encrypts data source connection configurations at rest.

When blank, the application still starts and the affected features raise no startup error, but they fail closed at runtime: every encryption or decryption attempt throws `REGISTRY_UNAVAILABLE` with the message "`YICORE_INTERACTION_MASTER_KEY` 未配置" or "`YICORE_DATASOURCE_MASTER_KEY` 未配置" (unconfigured), with no plaintext fallback. Each cipher uses one master key and provides neither dual-key reading nor automatic re-encryption rotation. Replacing a key without ciphertext migration prevents the current instance from decrypting existing ciphertext. Back up keys and data offline before use, retaining old keys for controlled recovery. Before rotation, verify ciphertext migration and recovery in an isolated environment; see the [Secret Rotation Runbook](secret-rotation-runbook.md).

## Webhook Ingress Limits

| Property | Repository Default | Description |
| --- | --- | --- |
| `yicore.interaction.max-webhook-request-bytes` | `1048576` (1 MiB) | Limits encrypted Webhook request bodies before JSON parsing, authentication, and decryption; oversized requests return HTTP 413; override with `YICORE_WEBHOOK_MAX_REQUEST_BYTES` |
| `yicore.interaction.allowed-clock-skew` | `5m` | Allowed clock skew on either side of an encrypted Webhook timestamp; must be nonnegative |
| `yicore.interaction.nonce-ttl` | `11m` | Database retention for replay nonces; must be at least twice the clock skew plus one second, or startup fails; the duration must also fit in microseconds |

The bundled UI nginx uses `YICORE_WEBHOOK_MAX_REQUEST_BYTES` for `/api/webhook/` (default 1 MiB) and `YICORE_ENGINE_MAX_BODY_BYTES` for `/api/engine/` (default 5 MiB); other `/api/` requests remain limited to 1 MiB. Compose passes both values to the application and UI, and the UI image renders its nginx template at startup. Values must be integer byte counts from 1 to 2147483646. Rebuild both containers after changing these variables; changing only a Spring property does not update nginx. The encrypted envelope also bounds the character length of `version`, `nonce`, `encryptedKey`, `iv`, `bizData`, and `sign` before authentication, returning HTTP 400 when exceeded.

## Engine Console Request Body

| Property | Default | Description |
| --- | --- | --- |
| `yicore.engine.max-body-bytes` | `5242880` | Request body limit in bytes for `/api/engine/**` (`YICORE_ENGINE_MAX_BODY_BYTES`); both declared length and bytes read are bounded, and oversized chunked requests return HTTP 413 before parsing; range 1–2147483646 |

## Outbound HTTP

| Property | Default | Description |
| --- | --- | --- |
| `yicore.http.max-response-bytes` | `1048576` (1 MiB) | Maximum response body for HTTP data sources; encrypted callbacks discard response bodies |

HTTP data sources and encrypted callbacks use one outbound transport policy: HTTP data sources allow only HTTP(S) on the default ports (80/443), while encrypted callbacks allow only HTTPS on ports 1-65535. DNS is resolved once and connections are pinned to the validated public address set, proxies and redirects are disabled, and connection and whole-request timeouts are enforced centrally.

HTTP data operations parse responses as JSON and do not accept a `responseType` field in the operation definition. Responses must contain one complete JSON document: malformed JSON, HTML error pages, trailing garbage, or a second document cause a non-retryable execution failure. An empty response returns `null`. Use `definition.responsePath` to select a response field before projecting the result through the public output contract.

## Data Source Execution Limits

MySQL data operations accept `definition.maxRows` from 1 to 1000, defaulting to 1000; queries fail when they exceed the limit rather than returning truncated results. The defaults and hard caps are 1 MiB per column and 2 MiB for the complete result. `maxColumnBytes` and `maxResultBytes` can only lower these budgets, enforced during reading. `single=true` accepts at most one row and returns `null` or the complete row object; multiple rows fail. MySQL streams rows, although the driver may still buffer the current row's packet. See [SQL Result Budgets](sql-result-budgets.md).

Connection tests and live data-operation previews pass a three-second execution budget to the connector; MySQL uses it as the SQL query timeout. HTTP operations default `definition.timeoutMs` to 5000, with a maximum of 10000. Pagination and retries share that cumulative budget, also bounded by the flow's remaining execution budget at runtime.

SQL data sources validate the outermost statement with a SQL AST. Ordinary, recursive, and multiple-CTE `SELECT` queries remain supported; CTE statements ending in `UPDATE`, `DELETE`, or another write operation are rejected before database access.

## Runtime and Script Worker

| Property | Default | Description |
| --- | --- | --- |
| `yicore.runtime.enabled` | `true` | Enables published-chain and component execution; when false, authoring/compilation remain available and execution endpoints return HTTP 503 |
| `yicore.runtime.worker-mode` | `PROCESS` | `PROCESS`, or `CONTAINER` with a custom launcher |
| `yicore.runtime.worker-java-executable` | Current JVM `java` | Worker Java executable |
| `yicore.runtime.worker-jar` | `yicore-script-worker/target/yicore-script-worker.jar` | Worker jar |
| `yicore.runtime.worker-temp-root` | `yicore-script-workers` under the system temp directory | Worker working-directory root |
| `yicore.runtime.worker-max-heap-mb` | `128` | Maximum process Worker heap |
| `yicore.runtime.worker-environment-allowlist` | Empty set | Environment variable names allowed into Workers |
| `yicore.runtime.worker-pool.max-workers-per-language` | `4` (Compose: `1`) | Worker process cap per language (`YICORE_WORKER_MAX_PER_LANGUAGE`); size for memory and CPU, or scripts may queue and fail after the 5-second queue timeout |
| `yicore.runtime.container-image` | `yicore-script-worker:latest` | Container-mode image |
| `yicore.runtime.container-memory-bytes` | `268435456` | Container memory limit |
| `yicore.runtime.container-cpu-limit` | `1.0` | Container CPU limit |
| `yicore.runtime.container-pids-limit` | `64` | Container PID limit |
| `yicore.runtime.container-tmpfs-bytes` | `16777216` | Container tmpfs limit |

The production Server image is pinned to GraalVM Community 25.6.5.1 (JDK 25.0.5.1), matching `org.graalvm.polyglot:js-community:25.6.5.1` and providing the Graal compiler used by JavaScript Workers. Source builds still use JDK 21. For `PROCESS` mode outside that container, `yicore.runtime.worker-java-executable` must point to GraalVM Community 25.6.5.1 (JDK 25.0.5.1)'s `java`/`java.exe` or an equivalent runtime with a JVMCI compiler compatible with GraalJS 25.6.5.1; a standard OpenJDK installation does not include the required LibGraal compiler. The startup argument `--yicore.runtime.worker-java-executable=YOUR_GRAALVM_JAVA_EXECUTABLE` selects a separate JVM for both Worker languages without changing Maven's build JDK.

The default 2 GiB Compose container gives the Server a 512 MiB maximum heap and allows one active Worker per language, each with a 128 MiB heap. Workers awaiting reclamation still count toward admission, up to four processes per language at the default cap. The maximum combined Server and Worker heaps are 1 GiB; remaining container memory is available for metaspace, Graal compilation, thread stacks, drivers, and tmpfs. This is not an RSS limit or throughput guarantee. Before increasing `YICORE_WORKER_MAX_PER_LANGUAGE` or `YICORE_RUNTIME_WORKER_MAX_HEAP_MB`, update the container budget and run the two-language capacity check in the actual image; see [Worker Capacity Verification](worker-capacity.md).

## Health Probes

- Liveness: `GET /actuator/health/liveness`, reporting only whether the JVM can continue running.
- Readiness: `GET /actuator/health/readiness`, aggregating database, Runtime Registry, Scheduler, and Worker pool state.
- When Runtime is explicitly disabled, Registry and Worker contributors report that state without blocking read-only or authoring traffic.

See [OpenTelemetry Observability](observability_EN.md) for the three-signal pipeline, operational metrics, and alert rules.

## Registry

| Property | Repository Default | Description |
| --- | --- | --- |
| `yicore.registry.cluster-sync.enabled` | `false` | Enables Redis Registry reconciliation; enable for multiple instances |
| `yicore.runtime.registry-reconcile-delay-ms` | `30000` | Full Registry-to-database reconciliation interval |


## Execution, Idempotency, and Callbacks

Async jobs encrypt the complete business result in `result_ciphertext` before persisting the terminal execution log. Recovery uses complete checkpoints only; execution evidence without a checkpoint produces `INDETERMINATE` for manual reconciliation. Trace status is `INCOMPLETE` until terminal-log persistence is confirmed, then becomes the actual status.

Decrypted async envelopes, result checkpoints, and callback envelopes must contain one non-null JSON object. Top-level `null`, trailing JSON, and garbage are payload errors and prevent business execution or callback dispatch. Results may contain `data=null`; JSON decimals retain their exact precision.

Cleanup for MySQL idempotency records (used when Redis is disabled) and interaction nonces deletes at most 1,000 rows per independently committed batch and 100 batches per round. A partial batch ends the round; reaching the budget emits a warning and leaves remaining records for the next round. Cleanup runs every hour for idempotency records and every five minutes for nonces.

Failed terminal writes are stored in a local durable journal and retried across restarts. Each instance needs its own private writable directory; Compose mounts a persistent volume. Journal capacity is 16 times the in-memory queue capacity (16,384 entries by default). Executions reserve capacity before running business logic or inserting a RUNNING record, including active reservations. Exhausted capacity returns `PERSISTENCE_FAILED`; successful finalization releases capacity.

Automatic retries expire seven days after `completedAt`; restarts and retries do not extend that deadline. Expired entries receive a final persistence attempt. Failure moves the result to `quarantine` and raises an alert for manual recovery. Failed quarantine retains the original file and retries with backoff; see [Observability](observability_EN.md).

| Property | Default | Description |
| --- | --- | --- |
| `yicore.execution.finalization-journal-dir` | `./data/finalization` | Local finalization journal, including the `component-audit` subdirectory; override with `YICORE_EXECUTION_FINALIZATION_JOURNAL_DIR` and mount a persistent volume in production |
| `yicore.execution.async.core-pool-size` | `4` | Core threads in the durable Worker's local execution pool |
| `yicore.execution.async.max-pool-size` | `16` | Maximum threads in the durable Worker's local execution pool |
| `yicore.execution.async.queue-capacity` | `200` | Bounded local Worker queue; MySQL Outbox remains the source of truth |
| `yicore.execution.async.max-pending-jobs` | `10000` | Cluster-wide QUEUED/RUNNING limit, checked under a database mutex for acceptance and dead-letter requeue; full capacity returns 429 without inserting a job |
| `yicore.execution.async.max-pending-jobs-per-consumer` | `1000` | Per-Consumer QUEUED/RUNNING limit; both limits must be positive and identical across instances; idempotent replay consumes no additional capacity |
| `yicore.execution.async.thread-name-prefix` | `yicore-exec-` | Thread-name prefix |
| `yicore.execution.async.max-attempts` | `3` | Maximum processing attempts captured for newly accepted jobs |
| `yicore.execution.async.backoff-ms` | `5000,30000,300000` | Retry backoff sequence selected by completed attempt count |
| `yicore.execution.async.lease-duration-ms` | `60000` | Database lease duration after a Worker claims a job |
| `yicore.execution.async.heartbeat-delay-ms` | `20000` | Interval for renewing locally active jobs owned by this instance |
| `yicore.execution.async.poll-delay-ms` | `1000` | Due-job polling interval |
| `yicore.execution.async.recovery-delay-ms` | `10000` | Expired-lease recovery scan interval |
| `yicore.execution.async.shutdown-grace-ms` | `30000` | Maximum wait for local work after claims stop |
| `yicore.execution.idempotency.ttl-hours` | `24` | Idempotency record TTL |
| `yicore.webhook-idempotency.cleanup-delay-ms` | `3600000` | Expired idempotency-row cleanup interval; the MySQL backend uses it when `yicore.redis.enabled=false` (`yc_webhook_idempotency`) |
| `yicore.execution.idempotency.fail-open` | `false` | Relax result persistence failure after execution; admission reads/reservations always fail closed |
| `yicore.execution.callback.thread-name-prefix` | `yicore-callback-` | Durable callback Worker thread-name prefix |
| `yicore.execution.callback.worker-threads` | `2` | Dedicated threads for single HTTP callback attempts |
| `yicore.execution.callback.max-in-flight` | `100` | Maximum deliveries held by this instance; claiming pauses at the limit while records remain in the MySQL Outbox |
| `yicore.execution.callback.connect-timeout-ms` | `3000` | Callback connection timeout |
| `yicore.execution.callback.read-timeout-ms` | `5000` | Callback read timeout |
| `yicore.execution.callback.max-attempts` | `3` | Maximum HTTP attempts captured for newly accepted callback deliveries |
| `yicore.execution.callback.backoff-ms` | `1000,5000,15000` | Durable retry backoff sequence selected by completed attempt count |
| `yicore.execution.callback.lease-duration-ms` | `60000` | Database lease duration after a Worker claims a callback |
| `yicore.execution.callback.heartbeat-delay-ms` | `20000` | Interval for renewing locally active callbacks; must be shorter than the lease |
| `yicore.execution.callback.poll-delay-ms` | `1000` | Due-callback polling interval |
| `yicore.execution.callback.recovery-delay-ms` | `10000` | Expired callback lease recovery interval |
| `yicore.execution.callback.shutdown-grace-ms` | `30000` | Maximum wait for local callbacks after claims stop |
| `yicore.execution.unknown-grace-ms` | `300000` | `UNKNOWN` reconciliation grace period |
| `yicore.execution.unknown-reconcile-batch-size` | `100` | Reconciliation batch size |

Once synchronous Webhook business execution starts, callback enqueue or idempotency-result persistence failures retain the original reservation. Retrying the same key returns its existing `execId`, `traceId`, and status without running the business action again. If callback enqueue fails and the status write succeeds, the replay status is `INDETERMINATE`; if that write also fails, the `ACCEPTED` reservation remains. Reconcile the execution log and callback Outbox before handling a missing callback; resubmitting the business operation or changing its idempotency key can duplicate side effects. Protection lasts only for the configured TTL, so external writes still need a stable downstream idempotency key. Admission reads/reservations always fail closed; explicit `fail-open` only relaxes result persistence failure after execution.

For synchronous Webhook preparation failures before business execution (such as a missing, disabled, or unpublished chain, invalid input, or failed preparation persistence), the reservation is completed as `FAILED` with the original `execId` owner condition only when the actual execution facade confirms that business has not started. The first request keeps its original error; retries with the same key replay `FAILED` without rerunning business. After confirming that no business side effect occurred, use a new business request/idempotency key for another attempt. A started or unknown execution phase retains the reservation. If failure completion itself cannot be persisted, the original reservation also remains, and a newer execution's reservation is never overwritten.

Completion atomically refreshes TTL only for a live `ACCEPTED`/`PENDING` reservation with the same `execId`. Expired, missing, replaced, or finalized reservations raise an idempotency storage exception, so a late execution cannot overwrite a newer snapshot. Redis compares and swaps the complete JSON value to preserve BIGINT execution IDs without Lua numeric precision loss; MySQL uses a conditional update.

A Redis idempotency snapshot must contain one JSON object. Empty or whitespace payloads, JSON `null`, and trailing JSON values are malformed records; they are neither missing keys nor usable first values. Replay rejects missing or blank status instead of defaulting to `ACCEPTED`. The configured storage wrapper prevents these read failures from starting business execution, including when `fail-open` is enabled, and retains the stored record for investigation.

Encrypted callbacks have no host allowlist property under `yicore.execution`. An administrator with Consumer-management permission registers a path-free HTTPS `callbackOrigin`, while requests may supply only a constrained relative `callbackPath`. Production deployments must still restrict callback targets through DNS policy and infrastructure egress controls.

`application.yml` maps these callback settings to `YICORE_CALLBACK_THREAD_NAME_PREFIX`, `YICORE_CALLBACK_WORKER_THREADS`, `YICORE_CALLBACK_MAX_IN_FLIGHT`, `YICORE_CALLBACK_CONNECT_TIMEOUT_MS`, `YICORE_CALLBACK_READ_TIMEOUT_MS`, `YICORE_CALLBACK_MAX_ATTEMPTS`, `YICORE_CALLBACK_BACKOFF_MS`, `YICORE_CALLBACK_LEASE_DURATION_MS`, `YICORE_CALLBACK_HEARTBEAT_DELAY_MS`, `YICORE_CALLBACK_POLL_DELAY_MS`, `YICORE_CALLBACK_RECOVERY_DELAY_MS`, and `YICORE_CALLBACK_SHUTDOWN_GRACE_MS`.

### Webhook admission consistency

Application startup validates `yicore.interaction.max-webhook-request-bytes` in `1..2147483646`, rejecting zero/negative values and preventing overflow in `limit + 1`; the default is 1 MiB.

The synchronous idempotency backend follows the Redis switch, but both deployments require the MySQL `yc_execution_admission` mutex for cross-mode checks. The lock covers admission/reservation, not business execution. Admission reads, mutex failures, and reservation failures always reject execution; `yicore.execution.idempotency.fail-open=true` cannot bypass these checks or cross-mode HTTP 409 conflicts. The option only relaxes handling of result persistence failure after execution (reported as `idempotencyBypassed`); new requests never start without a reservation during an admission storage failure.

## Data Retention and Permanent Archive

The archive Worker runs on `yicore.data-retention.cron` (every 10 minutes by default), interpreted in `Asia/Shanghai` by default. It copies eligible terminal hot rows in full to monthly archive partitions, then verifies and clears only the hot rows in the same transaction. Archive tables are permanent; the periods below apply only to the hot tier. See the [Data Retention Runbook](data-retention-runbook_EN.md) for troubleshooting, recovery, and partition maintenance.

| Property | Default | Description |
| --- | --- | --- |
| `yicore.data-retention.enabled` | `true` | Enables the archive run; when false, neither archive nor hot-tier cleanup runs |
| `yicore.data-retention.cron` | `0 */10 * * * *` | Spring Cron, runs every 10 minutes by default until caught up or the per-run batch cap is hit |
| `yicore.data-retention.zone` | `Asia/Shanghai` | Time zone used to interpret the Cron |
| `yicore.data-retention.batch-size` | `500` | Maximum rows locked, archived, and cleaned in one short transaction |
| `yicore.data-retention.max-batches-per-dataset` | `20` | Maximum batches per dataset in one scheduled run |
| `yicore.data-retention.troubleshooting-hot-days` | `14` | Hot-tier days for execution steps |
| `yicore.data-retention.business-hot-days` | `30` | Hot-tier days for asynchronous jobs |
| `yicore.data-retention.audit-hot-days` | `90` | Hot-tier days for terminal callbacks, execution summaries, and system audit records; minimum 31 days |

The values map to `YICORE_DATA_RETENTION_ENABLED`, `YICORE_DATA_RETENTION_CRON`, `YICORE_DATA_RETENTION_ZONE`, `YICORE_DATA_RETENTION_BATCH_SIZE`, `YICORE_DATA_RETENTION_MAX_BATCHES`, `YICORE_DATA_RETENTION_TROUBLESHOOTING_HOT_DAYS`, `YICORE_DATA_RETENTION_BUSINESS_HOT_DAYS`, and `YICORE_DATA_RETENTION_AUDIT_HOT_DAYS`.

Hot-retention lag alerts use the effective `yicore_data_retention_hot_policy_seconds` metric plus two days, automatically following custom retention periods. Disabling archiving exports `NaN` for this metric and suppresses lag alerts. Deploy the application and `docs/alerts/yicore-alerts.yml` together, then verify policy values and rules using the [retention runbook](data-retention-runbook_EN.md#metrics-and-alerts).

The four execution metrics GET endpoints, `/api/engine/metrics/{overview,trend,chain-top,node-top}`, require `startTime` and `endTime` as ISO 8601 timestamps with `Z` or an explicit offset; offsetless times are rejected. The interval includes its start and excludes its end, may span at most 31 days, and must start no earlier than the current time minus `audit-hot-days`; out-of-range queries return an invalid-request error. Trend buckets use UTC hours or calendar days, and response `bucketStart` labels include `UTC`.

## Scheduling

`yicore.job.provider` supports `none`, `local`, and `xxl`; the repository default is `none`. XXL executor and Admin addresses, credentials, Job Group, timeouts, and console paths live under `yicore.job.xxl.*`. See the [Job Scheduler SPI](spi-job-scheduler_EN.md).

## Docker Environment Variables

`.env.example` defines the Compose variables (major items below; `.env.example` remains the authoritative list. The five secret variables refuse to start Compose when blank):

- `YICORE_DB_URL`, `YICORE_DB_USER`, `YICORE_DB_PASSWORD`, `YICORE_DB_ROOT_PASSWORD`, `YICORE_MYSQL_PORT`
- `YICORE_REDIS_ENABLED`, `YICORE_REDIS_ADDRESS`, `YICORE_REDIS_PASSWORD`, `YICORE_REDIS_HOST_PORT`
- `YICORE_JWT_SECRET`, `YICORE_BOOTSTRAP_TOKEN`, `YICORE_ALLOW_RESET_ADMIN`, `YICORE_ALLOW_LOGIN_PROTECTION_UNLOCK`
- `YICORE_INTERACTION_MASTER_KEY`, `YICORE_DATASOURCE_MASTER_KEY`, `YICORE_WEBHOOK_MAX_REQUEST_BYTES`, `YICORE_ENGINE_MAX_BODY_BYTES`
- `YICORE_DEPLOYMENT_MODE` (`development` or `production`), `YICORE_TRUSTED_PROXIES`, `YICORE_CORS_ALLOWED_ORIGINS`, `YICORE_COOKIE_SECURE`, `YICORE_RUNTIME_ENABLED`, `YICORE_SWAGGER_ENABLED`
- `YICORE_AUTH_MAX_BODY_BYTES` (default `16384`, limits `/api/auth/*` request bodies)
- `OTEL_EXPORTER_OTLP_ENDPOINT`, `OTEL_EXPORTER_OTLP_PROTOCOL`, and other `OTEL_*` variables (all optional: Compose ships no Collector; `OTEL_EXPORTER_OTLP_HEADERS` is only needed when your own Collector requires auth headers)
- `YICORE_CALLBACK_WORKER_THREADS`, `YICORE_CALLBACK_MAX_IN_FLIGHT`
- `YICORE_EXECUTION_MAX_ATTEMPTS`, `YICORE_EXECUTION_BACKOFF_MS`
- `YICORE_EXECUTION_LEASE_DURATION_MS`, `YICORE_EXECUTION_HEARTBEAT_DELAY_MS`
- `YICORE_EXECUTION_POLL_DELAY_MS`, `YICORE_EXECUTION_RECOVERY_DELAY_MS`, `YICORE_EXECUTION_SHUTDOWN_GRACE_MS`
- `YICORE_DATA_RETENTION_ENABLED`, `YICORE_DATA_RETENTION_CRON`, `YICORE_DATA_RETENTION_ZONE`
- `YICORE_DATA_RETENTION_BATCH_SIZE`, `YICORE_DATA_RETENTION_MAX_BATCHES`
- `YICORE_DATA_RETENTION_TROUBLESHOOTING_HOT_DAYS`, `YICORE_DATA_RETENTION_BUSINESS_HOT_DAYS`, `YICORE_DATA_RETENTION_AUDIT_HOT_DAYS`
- `YICORE_JOB_PROVIDER`
- `YICORE_SERVER_PORT`, `YICORE_UI_PORT`

Production deployments must set `YICORE_DEPLOYMENT_MODE=production` and `YICORE_COOKIE_SECURE=true`; startup rejects production mode when Secure cookies are disabled. Local HTTP development remains available with `development` and `false`.

Authentication request bodies are limited before JSON parsing and return 413 when oversized. Initialization and login accept usernames up to 64 characters, passwords up to 72 UTF-8 bytes (matching BCrypt), and device/session identifiers up to 128 characters. Invalid fields return 400 before invoking the authentication service.

Account failure budgets use the stored username matched by the database query. Case, accent, and Unicode composition aliases considered equivalent by the database collation share account and address/device/session budgets. Unlocks and target audit references resolve the same stored username, so the startup command accepts database-equivalent aliases. Account protection runs after lookup and before BCrypt; source budgets and concurrency permits run before lookup.

Never commit an `.env` file containing real credentials. See [Security](security_EN.md) for production guidance.
