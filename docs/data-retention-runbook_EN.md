# Data Retention and Permanent Archive Runbook

[Simplified Chinese](data-retention-runbook.md) · **English**

The archive Worker runs every 10 minutes in `Asia/Shanghai` by default, until caught up or the per-run batch cap is hit. It locks a short batch of terminal hot rows, copies every stored field to the archive tier, verifies the counts, and only then clears the matching hot rows in the same transaction. Any failure rolls the batch back.

## Retention Policy


| Dataset | Hot retention | Archive table | Purpose |
| --- | --- | --- | --- |
| Execution steps `yc_exec_step` | 14 days | `yc_exec_step_archive` | Troubleshooting |
| Asynchronous jobs `yc_execution_job` | 30 days | `yc_execution_job_archive` | Business tracking |
| Terminal callbacks `yc_callback_delivery` | 90 days | `yc_callback_delivery_archive` | Audit |
| Execution summaries `yc_exec_log` | 90 days | `yc_exec_log_archive` | Audit |
| System audit `yc_audit_log` | 90 days | `yc_audit_log_archive` | Identity, authorization, and component execution audit |

Every archive table is partitioned monthly by `terminal_at` and retained permanently. These periods control only when hot rows are copied; they are not archive deletion deadlines. Archive partition retention can be configured via `yicore.data-retention.archive-partition-retention-months`: the default `0` means permanent retention, matching this commitment; when set above 0, a monthly maintenance task drops partitions past their retention (the manual `DROP PARTITION` prohibition in this runbook is unchanged). This explicit finite-retention policy also applies to an existing `p_history`: it is dropped only when its upper bound is at or before the first day of the cutoff month, so its entire range has expired; otherwise it is kept intact. `p_future` is never dropped. Missing, invalid, or non-month-start boundaries cause creation and deletion to be skipped for that table; dates are never guessed from partition names.

## Metrics and Alerts

| Metric | Tags | Use |
| --- | --- | --- |
| `yicore.data.retention.rows` | `dataset`, `operation` | Compare cumulative `archive` and `cleanup` rows |
| `yicore.data.retention.failures` | `dataset` | Identify rolled-back archive batches |
| `yicore.data.retention.batch.limit` | `dataset` | Counts runs whose batches all filled the budget; correlate with oldest timestamps to identify remaining backlog |
| `yicore.data.retention.oldest.timestamp` | `dataset`, `tier` | Track the oldest terminal hot or archive row; `NaN` initially or after a successful query of an empty table; a failed query retains the last successful value |
| `yicore.data.retention.hot.policy` | `dataset`, `tier="hot"` | Effective hot retention in seconds, following the current configuration; `NaN` when archiving is disabled |
| `yicore.data.retention.oldest.refresh.failures` | `dataset`, `tier` | Identify failed oldest-record timestamp refresh queries, separate from archive batch rollback counts |

A populated oldest timestamp does not establish that the current refresh succeeded or that the value is fresh. Before investigating backlog, check increases in `yicore.data.retention.oldest.refresh.failures` by `dataset` and `tier`, and inspect the `data retention oldest timestamp refresh failed` log entry. A failed refresh with no previous successful value remains `NaN`.

The Prometheus rules in `docs/alerts/yicore-alerts.yml` are:

- `YiCoreDataRetentionFailure` for a batch rollback during the previous 25 hours.
- `YiCoreDataRetentionLag` for a hot-tier oldest timestamp more than two days beyond policy.
- `YiCoreDataRetentionPolicyAbsent` when an oldest timestamp series has no matching policy series for ten minutes; check instance versions and metric export/relabeling.
- `YiCoreDataRetentionCountMismatch` when archive and cleanup observations differ for an instance and dataset.
- `YiCoreDataRetentionBatchBudgetExhausted` when a run fills its batch budget; inspect incoming eligible rows and hot oldest timestamps rather than assuming an SLO violation.

After remediation, confirm that failures stop increasing, the hot oldest timestamp advances, and the alert clears.

`YiCoreDataRetentionLag` compares the oldest terminal row age with `yicore_data_retention_hot_policy_seconds + 172800` using matching instance, dataset, and scrape labels. Default 14/30/90-day policies yield 16/32/92-day alert thresholds. A custom seven-day policy automatically yields nine days, and a 30-day policy yields 32 days, without editing rule constants. When `yicore.data-retention.enabled` is false, the policy series remains present with `NaN`, suppressing lag alerts. An empty hot table also exports a `NaN` oldest timestamp and does not fire. A missing policy does not use a guessed default; `YiCoreDataRetentionPolicyAbsent` warns instead.

Deploy the application and rules together and preserve identical instance, dataset, and scrape labels on both metrics; do not independently aggregate or relabel one of them. Before switching rules, check every dataset's policy value against the effective configuration. From `docs/alerts`, run `promtool check rules yicore-alerts.yml` and `promtool test rules yicore-alerts.test.yml`. The rule tests cover defaults, custom seven/30-day policies, disabled retention, empty tables, and missing policies.

## Failed Batch Investigation

1. Inspect `yicore.data.retention.failures` by `dataset` and record when it first and most recently increased.
2. Read the `data retention batch failed` server log entry and classify the cause: database error, lock wait/deadlock, duplicate archive key, or count mismatch.
3. A duplicate archive key means that the source key and `terminal_at` already exist in the archive. Preserve that original archive value, inspect the hot row and its terminal time, and recover deliberately. Do not overwrite the conflict.
4. A count mismatch means a candidate lost eligibility after locking or changed concurrently. The transaction has rolled back; locate the state or lease transition first.
5. After the root cause is corrected, wait for the next schedule or invoke the same Worker in a controlled maintenance window. Never clear hot rows outside the archive verification path.

## Backlog Investigation

Inspect `tier="hot"` oldest timestamps by dataset. If a value exceeds the policy by two days, check that the Worker is enabled, the Cron is `0 */10 * * * *` (every 10 minutes by default), and the time zone is `Asia/Shanghai`. Then examine the 500-row batch size, 20-batch cap, database latency, lock waits, and retention indexes. Jobs and callbacks with a nonempty lease are active and must not be archived.

## Archive Capacity Budget

The theoretical per-dataset ceiling is `batch-size × max-batches-per-dataset / schedule interval in seconds`. Defaults yield `500 × 20 / 600 ≈ 16.7 rows/second`; batch duration and lock waits reduce actual throughput. Use the eligible step-row rate, not only chain executions, because each execution generates multiple steps.

Observe `yicore_data_retention_batch_limit_total`, hot oldest timestamps, and database latency before tuning `YICORE_DATA_RETENTION_BATCH_SIZE`, `YICORE_DATA_RETENTION_MAX_BATCHES`, and `YICORE_DATA_RETENTION_CRON`. A one-minute schedule with 500 rows and 10 batches theoretically handles 83.3 rows/second; first verify transaction latency and live-query SLOs in an isolated database. Rows beyond the per-run cap remain hot and resume next run, while every copy/delete batch keeps its checked transaction boundary.

Actual throughput should exceed the eligible incoming rate with headroom for recovery. Hot retention is not a hard deletion deadline. Default limits remain unchanged so archive work cannot run without bounds or monopolize the database.

## Partition Inventory

Use a read-only session to inventory archive partitions and rows:

```sql
SELECT table_name, partition_name, partition_description, table_rows
FROM information_schema.partitions
WHERE table_schema = DATABASE()
  AND table_name IN (
    'yc_exec_step_archive', 'yc_execution_job_archive',
    'yc_callback_delivery_archive', 'yc_exec_log_archive', 'yc_audit_log_archive'
  )
ORDER BY table_name, partition_ordinal_position;
```

`p_future` is the safety partition. If it contains rows, verify whether their `terminal_at` belongs to an unprepared future month before extending partitions during a maintenance window.

## Partition Extension

Use only `REORGANIZE PARTITION p_future` to pre-create future months. Do not reclaim history by dropping old partitions. In this template, replace `PARTITION_NAME` with the target partition name and `NEXT_MONTH_START` with the first day of the following month before execution:

```sql
ALTER TABLE `yc_exec_log_archive`
REORGANIZE PARTITION `p_future` INTO (
  PARTITION `PARTITION_NAME` VALUES LESS THAN ('NEXT_MONTH_START'),
  PARTITION `p_future` VALUES LESS THAN (MAXVALUE)
);
```

Apply the same boundary to the other three archive tables in the same maintenance window, then verify each table through `information_schema.partitions` and check the `p_future` row count.

## Capacity, Backup, and Restore Drills

Record table data size, index size, partition growth rate, backup window, and restore duration each month. Permanent archives must be included in database backup, off-site copies, and periodic restore drills. Confirm that the backup contains all five archive tables and partitions, and that restore preserves `terminal_at` partitioning, encrypted columns, and `archived_at` values.

Perform restore drills only on isolated instances. Verify row counts, composite keys, partition boundaries, ciphertext fields, and timestamps. Never return a drill result to a production hot table.

## Archive Partitions and Backups

Permanent archive retention is a product commitment: hot-tier retention is not an archive deletion deadline. The five archive tables live in the same database instance as the hot tables and share one database account and backup pipeline; master-key encryption covers only selected columns (such as `payload_ciphertext`) and not every archived field — the context snapshot `context_snapshot` and event detail `detail_json` are plaintext columns.

When a database backup leaks, archived business payloads leak with it: plaintext columns (context snapshots, event details) are directly readable, while ciphertext columns such as Webhook request envelopes (`payload_ciphertext`) can also be recovered if the interaction master key leaks alongside the backup or is stored carelessly. Encrypt backup media, restrict backup access, and keep the master key separate from database backups.

Data-subject deletion requests are handled with the capabilities that exist today:

- Data still in hot tables: before it reaches the archive, delete the matching hot rows (including execution steps and summaries) by `trace_id` or business key so they never enter the archive.
- Data already archived: the system currently offers no online deletion API and no subject-level bulk deletion. When deletion is genuinely required, follow a DBA procedure to locate and delete archive rows by their unique keys in a maintenance window, confirming the scope before the operation and reconciling row counts afterward.

The DELETE prohibition in "Prohibited Operations" targets capacity management and operational repair. Data-subject deletion is a separate compliance process and is not covered by that prohibition, but `TRUNCATE` and `DROP PARTITION` remain forbidden as bulk mechanisms.

## Single Dead-Letter Recovery

Restore a single terminal callback or job only for a justified business recovery. First verify that the hot table has no primary-key or business idempotency conflict. In one transaction, use an explicit-column `INSERT ... SELECT` from the archive. The archive copy remains unchanged.

```sql
START TRANSACTION;

INSERT INTO yc_callback_delivery (
  delivery_id, exec_id, trace_id, source, event_type, consumer_code,
  callback_path, delivery_key, payload_ciphertext, status, attempt_count,
  max_attempts, next_attempt_at, lease_owner, lease_until, last_http_status,
  last_error_code, last_error_message, first_attempt_at, completed_at,
  dead_lettered_at, create_time, update_time
)
SELECT
  delivery_id, exec_id, trace_id, source, event_type, consumer_code,
  callback_path, delivery_key, payload_ciphertext, status, attempt_count,
  max_attempts, next_attempt_at, lease_owner, lease_until, last_http_status,
  last_error_code, last_error_message, first_attempt_at, completed_at,
  dead_lettered_at, create_time, update_time
FROM yc_callback_delivery_archive
WHERE delivery_id = :delivery_id AND terminal_at = :terminal_at;

COMMIT;
```

Immediately call the existing `POST /api/callback-deliveries/{deliveryId}/redrive` API after commit so the dead-letter re-enters the controlled retry flow. Do not change its status directly to `PENDING`.

## Recovery Verification

1. `yicore.data.retention.failures` does not continue to increase.
2. The relevant hot-tier oldest timestamp advances.
3. `YiCoreDataRetentionFailure`, `YiCoreDataRetentionLag`, and `YiCoreDataRetentionCountMismatch` return to normal.
4. The target dead-letter API state and receiver idempotency outcome are correct.

## Prohibited Operations

- Do not run `DELETE` against an archive table.
- Do not run `TRUNCATE` against an archive table.
- Do not run `DROP PARTITION` against an archive table.
- Do not clear a hot table by bypassing archive insertion, count verification, and transaction rollback.

Permanent archive data is audit and troubleshooting evidence. Capacity management uses backups, partition pre-creation, and storage expansion, not destructive history removal.

## System Audit Queries and Recovery

`yc_audit_log` is archived by `create_time`, preserving the actor, target tenant, and details. Archive `terminal_at` equals the original creation time; metrics use `dataset="audit_log"`. The existing `audit-hot-days` policy applies (90 days by default), with permanent archive retention by default. Accepted component `STARTED` records are retained without inferring a business outcome.

`GET /api/system/audit` queries both hot and archive tables, defaulting to the previous 30 days. Explicit ISO 8601 `from` / `until` timestamps must include a timezone; intervals include the start and exclude the end and span at most 31 days. Historical queries are independent of the hot cutoff. `current` defaults to 1 and `size` to 20 (maximum 100); rows sort by creation time and ID descending. Both tiers enforce the same tenant filter; platform administrators can query across tenants. Repeatable-read snapshots prevent gaps or duplicates when archival moves rows during a query.

Component audit completion retries update only audit metadata and never execute business actions. Their journal is under `finalization-journal-dir/component-audit`, using the same durable-volume and per-instance directory requirements; unresolved entries are quarantined after seven days. If both the database and journal are unavailable, the API still returns the known result, the database retains `STARTED`, and an ERROR identifies executionId/auditId for manual reconciliation against caller results and actual side effects. Do not repeat business execution to repair audit records. The existing Windows directory-fsync limitation applies: process-restart recovery is supported, power-loss durability is not guaranteed.
