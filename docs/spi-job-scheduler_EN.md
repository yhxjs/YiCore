# JobScheduler SPI

[Simplified Chinese](spi-job-scheduler.md) · **English**

YiCore uses `yc_job_trigger` as the authoritative source for scheduling configuration. A `JobScheduler` provider materializes each trigger in a concrete scheduler.

## Contract

| Type | Responsibility |
| --- | --- |
| `JobScheduler` | `schedule` and `update` return synchronization results; `pause` and `resume` use job keys, while `remove` accepts the full trigger specification |
| `JobTriggerSpec` | Immutable trigger ID, job key, chain, cron expression, time zone, parameters, paused state, and external ID |
| `JobHandler` | Enters the published-chain execution facade when a job becomes due |
| `JobSyncResult` | `synced`, `failed`, or `none` |

Saving a trigger requires a positive `chainId`. The server validates the published flow and stores its code from that ID. Execution and authorization use the persisted chain ID; clients do not submit `chainCode`.

## Providers

Set `yicore.job.provider=none|local|xxl`:

| Value | Implementation | Intended Use |
| --- | --- | --- |
| `none` | `NoOpJobScheduler` | Scheduling disabled by default |
| `local` | `LocalCronJobScheduler` | In-process cron for one instance; multiple instances trigger duplicates |
| `xxl` | `XxlJobScheduler` | Synchronizes with XXL Admin and receives callbacks through the YiCore executor |

LOCAL triggers validate the cron expression and time zone before saving; the in-process schedule changes only after the database transaction commits. An application failure sets `sync_status` to `FAILED` and retains its error. Reconciliation retries the latest database state, or call `POST /api/engine/job-trigger/{id}/retry-sync` for an immediate retry. Startup locks and reloads each row so an earlier query snapshot cannot revive a paused, deleted, or renamed schedule. Renames and deletions remove the old schedule after the desired state applies successfully; transaction rollback leaves the existing schedule intact.

## XXL-JOB

When a trigger is saved, `YcJobTriggerService` first writes `yc_job_trigger` and calls the XXL Admin console API after the transaction commits to create, update, start, stop, or remove the job. A successful synchronization stores `xxl_job_id` and `SYNCED`. A failure preserves the local configuration and records `FAILED` with the error. Retry with `POST /api/engine/job-trigger/{id}/retry-sync`.

Synchronization holds a database row lock from reading the latest configuration through recording the result. Editing, deleting, and retrying also lock before reading, preventing stale requests from different instances from overwriting newer configuration. Editing the same trigger may therefore wait for an Admin operation bounded by the connection/read timeouts. Different triggers use separate locks. Local-provider renames and deletions also clean up the old cron schedule after commit, preserving it on rollback.

The reconciler runs every `yicore.job.sync.reconcile-delay` (30 seconds by default), selecting up to `batch-size` (100 by default) rows per batch. It processes `PENDING`, retryable `FAILED`, and `SYNCING` older than `claim-timeout` (60 seconds by default), and rotates through undeleted `SYNCED` jobs. A client timeout does not terminate an Admin request: later reconciliation repairs drift caused by a delayed old request using the latest local configuration. It reads remote jobs through pagination before writing, changes configuration or run status only when they differ, and never restarts an already matching job. Read failures are retried as failures, not treated as missing jobs. Completed deletions are not periodically replayed.

This provides eventual convergence, not an atomic transaction between the database and Admin. Temporary drift remains possible; recovery depends on batch rotation, Admin availability, and request latency. The ordinary XXL 2.4.x update API cannot change `glueType`: synchronization explicitly fails if the remote mode is not `BEAN`, requiring correction in Admin. The creation remark `glueRemark` is excluded from periodic configuration checks. A create request that times out before returning an external ID still leaves remote identity uncertain. `SYNCED` does not guarantee exactly-once execution across systems.

The executor receives parameters through `@XxlJob("yicoreChainHandler")` and invokes the published chain through the shared `JobHandler`.

Jobs use a versioned `executorParam` envelope that separates control fields from business parameters:

```json
{
  "_yicoreExecutorParamVersion": 2,
  "trigger": {"triggerId": 101, "jobKey": "orders", "chainCode": "orders-chain", "chainId": 12, "zoneId": "UTC"},
  "paramsJson": "{\"chainCode\":\"business-value\",\"customerId\":42}"
}
```

`triggerId` is the positive integer `yc_job_trigger.id`. Execution reads the current task and execution user by this immutable ID, so renaming or reusing a job key cannot change a callback's identity. The remote description is fixed to `yicore-trigger:<triggerId>` for lookup and reconciliation when the external ID has not yet been persisted. `trigger` also contains the scheduler's `jobKey`, `chainCode`, `chainId`, and `zoneId`. Business `paramsJson` reaches `JobHandler` as the original string, retaining all same-named fields and its original content, as with the local provider. Invalid or unsupported envelopes fail execution instead of falling back to a different chain. Only version 2 envelopes are accepted.

Executor logs and XXL success/failure messages contain only the numeric XXL job ID and controlled error codes. They omit business payloads and original exception messages; use the ID to correlate failed executions with their jobs.

```yaml
yicore:
  job:
    provider: xxl
    xxl:
      admin-addresses: http://127.0.0.1:8080/xxl-job-admin
      access-token: ${YICORE_XXL_ACCESS_TOKEN:}
      appname: yicore-executor
      port: 9999
      log-retention-days: 30
      admin-username: ${YICORE_XXL_ADMIN_USERNAME:}
      admin-password: ${YICORE_XXL_ADMIN_PASSWORD:}
      job-group: 1
      executor-handler: yicoreChainHandler
      connect-timeout-ms: 5000
      read-timeout-ms: 15000
```

With `provider=xxl`, configuration is validated during startup and invalid values fail fast. Every comma-separated `admin-addresses` entry must be a valid HTTP(S) URI; `admin-username` and `admin-password` must be non-blank and must not use `admin/123456`; `job-group` must be positive; executor `port` must be between 0 and 65535; `log-retention-days` must be at least 3 because XXL otherwise does not start its log cleanup thread; and both timeouts must be positive. `access-token`, `appname`, and `executor-handler` must also be non-blank. Production deployments should restrict network access between the executor and Admin.

The default `provider=none` does not create or validate the XXL properties bean, so XXL credentials are not required to start. Set `YICORE_XXL_ACCESS_TOKEN`, `YICORE_XXL_ADMIN_USERNAME`, and `YICORE_XXL_ADMIN_PASSWORD` before switching to `xxl`.

The default integration targets the XXL-JOB 2.4.x console form APIs: `/login`, `/jobinfo/pageList`, `/jobinfo/add`, `/jobinfo/update`, `/jobinfo/remove`, `/jobinfo/start`, and `/jobinfo/stop`. Override these paths with the corresponding `yicore.job.xxl.*-path` properties. Queries and writes clear the old cookie and log in before retrying once on an explicit session failure (401, login redirect, login page, or unauthenticated response). A paginated query shares one refresh allowance across all pages. Ordinary business failures are returned without retrying.

At startup, `JobTriggerStartupLoader` loads unpaused records. With the XXL provider, it restores external IDs and resynchronizes status. A single synchronization failure does not prevent application startup.

## Custom Providers

Implement `JobScheduler`, register it as a Spring Bean, and select it through conditional configuration. A custom implementation must:

- Identify tasks by persistent `triggerId`, retain it in callbacks, and make repeated schedule and update operations idempotent; mutable job keys are not persistent identities.
- Implement pause, resume, and remove correctly.
- Convert external-system errors into controlled synchronization results without exposing credentials.
- Invoke `JobHandler` and never bypass the published-chain execution facade.
