# OpenTelemetry Observability

YiCore Server uses the OpenTelemetry Spring Boot Starter to send traces, metrics, and logs through one OTLP Collector pipeline. The SDK is disabled by default. Enable it in production after a Collector is available:

```env
OTEL_SDK_DISABLED=false
OTEL_SERVICE_NAME=yicore-server
OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf
```

`OTEL_TRACES_EXPORTER`, `OTEL_METRICS_EXPORTER`, and `OTEL_LOGS_EXPORTER` all default to `otlp`. The same SDK correlates and exports Spring MVC, JDBC, Logback/MDC, and Micrometer telemetry. Compose does not bundle a Collector; `otel-collector` must resolve on the same network, or the endpoint must be overridden.

The global exception handler emits one `internal error` diagnostic for each internal 5xx failure, using the response's `traceId`. It records the classified error code, exception and root cause types, up to 12 root stack frames, and SQLState/database error code when available. Exception messages, SQL, parameters, and raw JDBC throwables are omitted. Persistence responses use a generic data-operation failure message; find diagnostics by `traceId` and `code=PERSISTENCE_FAILED`.

## Operational Metrics

| Micrometer name | Tags | Meaning |
| --- | --- | --- |
| `yicore.execution.rejections` | none | Rejected asynchronous business executions |
| `yicore.execution.jobs` | `outcome` | Durable job events bounded to `accepted`, `claimed`, `recovered`, `checkpoint_recovered`, `retried`, `dead_lettered`, `cancelled`, `succeeded`, `failed`, `indeterminate`, `claim_failed`, and `rejected`; `checkpoint_recovered` is the subset of `recovered` that resumes delivery from a complete result checkpoint; `indeterminate` requires manual outcome reconciliation, while `rejected` includes admission limits and local Worker rejection |
| `yicore.execution.jobs.due` | none | Current `QUEUED` jobs whose execution time is due |
| `yicore.execution.jobs.expired_leases` | none | Current `RUNNING` jobs with expired leases |
| `yicore.callback.delivery.jobs` | `source`, `outcome` | Durable callback events; source is bounded to `sync`, `async`, or `unknown`, and outcome to `accepted`, `claimed`, `recovered`, `retried`, `delivered`, `dead_lettered`, `redriven`, or `unknown` |
| `yicore.callback.delivery.due` | none | Current `PENDING` callbacks whose delivery time is due |
| `yicore.callback.delivery.expired_leases` | none | Current `IN_FLIGHT` callbacks with expired leases |
| `yicore.callback.delivery.dead_letters` | none | Current `DEAD_LETTER` callbacks |
| `yicore.telemetry.failures` | none | Telemetry registration, recording, and execution/callback backlog sampling failures; initialized to zero at startup and isolated from business results |
| `yicore.callback.attempts` | `outcome` | HTTP callback attempts: `success`, `non_2xx`, or `error` |
| `yicore.callback.deliveries` | `outcome` | Final callback results: `success` or `failed` |
| `yicore.worker.pool.workers` / `idle` / `busy` / `waiting` | `language` | Groovy and JavaScript Worker capacity and waiters |
| `yicore.registry.reconciliations` | `trigger`, `outcome` | Publisher- or listener-triggered Registry reconciliation |
| `yicore.chain.publications` | `operation`, `outcome` | Publish and rollback outcomes |
| `yicore.auth.login.failures` | `scope=account|address|device|session` | Recorded administrator password failures |
| `yicore.auth.login.blocks` | `scope=address|device|session` | Hard blocks attributed to an address, device, or session scope |
| `yicore.auth.login.risk.transitions` | `level=elevated|high` | First transition into elevated or high aggregate account risk |
| `yicore.auth.login.unlocks` | `channel=api|startup`, `outcome=success|failure` | Unlock results from the JWT API or startup command |
| `yicore.data.retention.rows` | `dataset`, `operation` | Rows archived or cleaned; datasets are bounded to `exec_step`, `callback_delivery`, `execution_job`, `exec_log`, `audit_log`, and operations to `archive`, `cleanup` |
| `yicore.data.retention.failures` | `dataset` | Archive batch transaction rollbacks, with one of the five bounded dataset tags |
| `yicore.data.retention.oldest.timestamp` | `dataset`, `tier` | Unix seconds for the oldest terminal row in the hot or permanent archive tier; `NaN` initially or after a successful query of an empty table; a failed query retains the last successful value; refreshed at startup and after each archive run |
| `yicore.data.retention.oldest.refresh.failures` | `dataset`, `tier` | Failed oldest-record timestamp refresh queries, separate from archive batch rollback counts |

A populated oldest timestamp does not establish that the current refresh succeeded or that the value is fresh. Check increases in `yicore.data.retention.oldest.refresh.failures` by `dataset` and `tier`, together with the `data retention oldest timestamp refresh failed` log entry. A failed refresh with no previous successful value remains `NaN`.

Callback attempts, callback deliveries, Registry reconciliation, and publication also expose duration histograms named `yicore.callback.attempt.duration`, `yicore.callback.delivery.duration`, `yicore.registry.reconciliation.duration`, and `yicore.chain.publication.duration` (note: singular forms, unlike the plural counter names). Every custom tag is a bounded enum; chain names, URLs, users, and trace IDs are never metric labels.

## Login Protection and Unlocks

`YiCoreLoginRiskHigh` fires when a high-risk transition occurs within five minutes. First inspect `login_risk_transition` summary logs in the same time window, trusted-proxy configuration, and traffic sources. Risk-level alerts and the temporary account lock are separate signals: by default, 100 failures block new logins from every address before password verification; existing JWTs remain valid. Mitigate abnormal sources before unlocking. Do not merely raise thresholds or repeatedly unlock during an attack. The default 15-minute fixed window expires automatically; use the recovery procedure below when needed.

While a valid administrator JWT remains available, send `{"reason":"INC-EXAMPLE"}` to `POST /api/auth/login-protection/unlock`. The authenticated administrator is both operator and target; a reason is required and must be only a ticket or incident identifier. If no valid JWT remains, stop the normal instance and run:

```text
java -jar yicore-server.jar \
  --yicore-unlock-login=admin \
  --yicore-unlock-login-reason=INC-EXAMPLE \
  --yicore.security.allow-login-protection-unlock=true
```

The startup fallback is disabled by default and must be disabled again immediately. Every attempt emits one `login_protection_unlock` structured audit with channel, outcome, sanitized reason, and summarized subjects; failures use bounded reason codes and omit exception messages. Unlocking rotates only the login-protection generation: it neither revokes JWTs nor scans or deletes Redis keys.

Without Redis, failure windows and generations are local to one JVM. Deployments with multiple instances must use shared Redis for an API or startup unlock to take effect everywhere immediately. After mitigation, verify that the formerly blocked scope reaches password verification, `yicore.auth.login.unlocks` increases exactly once, anomalous failure growth stops, and `YiCoreLoginRiskHigh` clears.

## Durable Callback Delivery

Webhook requests enqueue an encrypted callback envelope in the MySQL `yc_callback_delivery` Outbox when they include `callbackPath`; asynchronous requests require it, while synchronous requests may omit it. Execution reaches its terminal state without waiting for callback HTTP. A lease-based Worker performs `PENDING -> IN_FLIGHT -> PENDING | DELIVERED | DEAD_LETTER`; operator redrive is the only `DEAD_LETTER -> PENDING` transition.

Every HTTP attempt carries a stable `X-YiCore-Delivery-Key`, which receivers should use for idempotent consumption. Retries and operator redrives of one delivery retain the same key.

The JWT-protected operator endpoints are:

- `GET /api/callback-deliveries/by-execution/{execId}` returns sanitized delivery state.
- `POST /api/callback-deliveries/{deliveryId}/redrive` requeues a dead letter with the current retry ceiling.

Responses exclude encrypted payloads, callback paths, consumers, delivery keys, and lease owners. A concurrent state change returns a conflict and does not enqueue twice.

## Alerts and Response

`YiCoreTelemetryFailures` fires when the failure counter increased in the last five minutes and that condition lasts two minutes. Failed queries for the five execution/callback backlog gauges remain `NaN`, never zero. Each instance emits at most one `telemetry measurement failed` warning per minute containing only the metric/operation and exception type, without SQL, parameters, or exception text. Inspect the affected metric, query permissions, and timeouts; verify that successful sampling resumes and the failure counter stops increasing. The alert clears once the last failure leaves the five-minute window. This complements the missing-pipeline alert: exporting other metrics does not establish that backlog sampling is healthy.

Prometheus examples are in [`alerts/yicore-alerts.yml`](alerts/yicore-alerts.yml). When the Collector exports to another backend, preserve these thresholds and translate only the backend-specific metric names. The rules use Prometheus naming: dotted Micrometer names become underscores and counters gain a `_total` suffix, so `yicore.execution.jobs` is exported as `yicore_execution_jobs_total`. Every rule depends on metrics reported by the OTel SDK: with `OTEL_SDK_DISABLED=true` (the default) or an unreachable Collector, metrics stop flowing and every other rule in the file is ineffective. The first rule, `YiCoreMetricsAbsent`, watches for that state with `absent(yicore_execution_jobs_total)`.

The [Data Retention Runbook](data-retention-runbook_EN.md) covers retention alerts, permanent archive partition maintenance, recovery, and operating limits.

- Execution rejection: HTTP 429 indicates the global or per-Consumer QUEUED/RUNNING admission limit was reached. Inspect backlog and `yicore.execution.async.max-pending-jobs` / `max-pending-jobs-per-consumer`, reduce submissions, and wait for completion or cancellation. Retry with the same business idempotency key and a new encrypted envelope. `rejected` also counts local Worker rejection: inspect active, queued, and queue-remaining meters for `ycExecuteExecutor`; rejected claims return to the Outbox. Size limits against consumption and storage budgets, use identical limits across instances, and avoid continuously raising limits to mask backlog.
- Indeterminate execution: when `yicore.execution.jobs{outcome="indeterminate"}` increases, reconcile the original business side effect against the execution log; do not retry the action automatically before establishing its result.
- Corrupt finalization journal: alert on ERROR logs containing `Corrupt finalization journal entry quarantined` or `Unable to quarantine corrupt finalization journal entry`. Inspect the instance's `yicore.execution.finalization-journal-dir/quarantine`, retain the original file, and reconcile the finalization manually. If quarantine fails, the original file remains in the journal root.
- Component audit completion: `Component audit completion deferred` signals that the known result is returned while audit completion is retried from `finalization-journal-dir/component-audit`. Alert on `Component audit journal unavailable` and `Component audit completion not queued` ERROR logs; reconcile executionId/auditId with the accepted `STARTED` record, caller result, and actual side effect. Never replay business execution to repair audit metadata. The same corrupt/expired journal recovery procedure applies within this subdirectory.
- Trailing journal content: an otherwise valid first JSON object followed by another value or garbage is corrupt. Recovery quarantines the complete original file. Removal and expiration quarantine reject the entry before deleting or moving it, preserving its contents and inventory count for later recovery and review.
- Callback Outbox backlog: correlate `delivery.due` with `delivery.jobs` to identify insufficient local concurrency, stopped polling, or repeated downstream timeouts.
- Expired callback leases: inspect instance exits, executor blockage, and lease/heartbeat settings. Stabilize the instances when recovery counts keep increasing.
- Callback dead letters: use the error code and last HTTP status to identify permanent failures or retry exhaustion, then use the redrive API after remediation instead of editing database state.
- Callback failures: use correlated traces and logs to verify destination latency and status. Isolate slow destinations or lower timeouts before increasing retries.
- Worker waiters: identify the affected `language`, inspect Worker startup failures and resource limits, then adjust that language pool.
- Registry reconciliation failure: check database and Redis connectivity plus resource revisions, then trigger an authoritative database reconciliation after recovery.
- Elevated login risk: inspect summarized logs, the trusted-proxy chain, and source distribution, then unlock through the procedure above only after confirming the attack. Review the account-lock threshold and window rather than merely increasing lock strength.
- Slow or failed publication: use the correlated trace to isolate validation, transaction, or Registry refresh latency; do not retry until the prior outcome is known.
- Data retention failure, lag, or archive/cleanup mismatch: inspect the failure counter and oldest timestamp by `dataset`, then follow the runbook to investigate database errors, lock waits, or duplicate archive keys. Do not attempt a destructive archive-tier repair.

After mitigation, verify that the alert clears and failure counters stop increasing, and retain the trace and time window for review.
