# 数据保留与永久归档运行手册

**简体中文** · [English](data-retention-runbook_EN.md)

本文用于运行和排查 YiCore 的终态执行数据归档。归档 Worker 默认每 10 分钟（`Asia/Shanghai`）运行一轮，直到追平或达到单轮批数上限。它先将一个短事务锁定的热表行完整写入归档表，再核验行数并清理对应热表行；任何一步失败都会回滚该批事务。

## 保留策略


| 数据集 | 热层保留期 | 归档表 | 目的 |
| --- | --- | --- | --- |
| 执行步骤 `yc_exec_step` | 14 天 | `yc_exec_step_archive` | 故障排查 |
| 异步任务 `yc_execution_job` | 30 天 | `yc_execution_job_archive` | 业务追踪 |
| 终态回调 `yc_callback_delivery` | 90 天 | `yc_callback_delivery_archive` | 审计 |
| 执行摘要 `yc_exec_log` | 90 天 | `yc_exec_log_archive` | 审计 |
| 系统操作审计 `yc_audit_log` | 90 天 | `yc_audit_log_archive` | 身份、授权和组件执行审计 |

所有归档表按 `terminal_at` 月分区，并永久保留。保留期只决定何时从热层复制，不是归档层的删除期限。归档分区保留期可通过 `yicore.data-retention.archive-partition-retention-months` 配置：默认 `0` 表示永久保留，与上述承诺一致；配置为正数时，月度维护任务将 `DROP` 超期分区（不改变本手册对人工 `DROP PARTITION` 的禁令）。此显式有限保留策略也适用于已有 `p_history`：仅当它的上界不晚于保留截止月首日、整个分区均已过期时才删除；若仍包含截止月或更近数据则完整保留。`p_future` 永不删除；边界元数据缺失、无效或不是月初时，该表跳过建分区和删除，不根据分区名猜日期。

## 指标与告警

| 指标 | 标签 | 用途 |
| --- | --- | --- |
| `yicore.data.retention.rows` | `dataset`、`operation` | 对比 `archive` 与 `cleanup` 的累计行数 |
| `yicore.data.retention.failures` | `dataset` | 识别已回滚的归档批次 |
| `yicore.data.retention.batch.limit` | `dataset` | 每轮所有批次均满时递增，提示预算耗尽；需结合最老时间判断是否仍有积压 |
| `yicore.data.retention.oldest.timestamp` | `dataset`、`tier` | 观察热层积压及归档层最早记录；初始无值或成功查询为空表时为 `NaN`，查询失败保留最近成功值 |
| `yicore.data.retention.hot.policy` | `dataset`、`tier="hot"` | 实际热层保留期（秒）；跟随当前配置，关闭归档时为 `NaN` |
| `yicore.data.retention.oldest.refresh.failures` | `dataset`、`tier` | 识别最老记录时间查询刷新失败，独立于归档批次回滚计数 |

最老时间有值不代表本轮刷新成功，也不能证明值仍然新鲜。排查积压前，按 `dataset`、`tier` 检查 `yicore.data.retention.oldest.refresh.failures` 的增长，并查看 `data retention oldest timestamp refresh failed` 日志；失败前尚无成功值时仍为 `NaN`。

告警规则位于 `docs/alerts/yicore-alerts.yml`：

- `YiCoreDataRetentionFailure`：过去 25 小时任一数据集发生批次回滚。
- `YiCoreDataRetentionLag`：热层最老终态记录比目标保留期多滞后两天。
- `YiCoreDataRetentionPolicyAbsent`：最老时间指标存在但对应策略指标连续 10 分钟缺失，无法判断积压；检查实例版本和指标导出/重标签配置。
- `YiCoreDataRetentionCountMismatch`：同一实例和数据集的归档行数与清理行数不一致。
- `YiCoreDataRetentionBatchBudgetExhausted`：单轮触顶后检查待归档行速率与热层最老时间；触顶本身不证明已经超过保留 SLO。

处理后确认失败计数不再增长、热层最老时间推进且告警恢复。

`YiCoreDataRetentionLag` 按同一组实例和数据集标签，将最老终态记录年龄与 `yicore_data_retention_hot_policy_seconds + 172800` 比较。默认 14/30/90 天对应 16/32/92 天告警线；自定义为 7 天时自动变为 9 天，自定义为 30 天时自动变为 32 天，无需修改规则常量。关闭 `yicore.data-retention.enabled` 时策略指标仍存在、值为 `NaN`，不产生积压告警；空热表的最老时间为 `NaN`，也不产生积压告警。若策略指标缺失，不猜测默认值，由 `YiCoreDataRetentionPolicyAbsent` 报警。

部署时同时更新应用与规则，保持两个指标的实例、数据集及抓取标签一致；不要独立聚合或重标签其中一个指标。切换规则前，检查每个数据集的策略值与生效配置一致，并在 `docs/alerts` 运行 `promtool check rules yicore-alerts.yml` 和 `promtool test rules yicore-alerts.test.yml`。规则测试覆盖默认值、7/30 天自定义策略、禁用、空表和缺失策略。

## 失败批次排查

1. 按 `dataset` 查询 `yicore.data.retention.failures`，记录首次和最近一次增长时间。
2. 检查 Server 日志中的 `data retention batch failed`，优先区分数据库连接错误、锁等待/死锁、重复归档键和行数不一致。
3. 重复归档键表示同一源键与 `terminal_at` 已在归档层存在。保留原归档值，确认热层记录和终态时间后再恢复；不要通过覆盖写入掩盖冲突。
4. 行数不一致表示候选在锁定后失去终态资格，或存在并发状态变化。该批会回滚，先定位状态或租约变更来源。
5. 修复根因后等待下一次计划执行，或在维护窗口内以受控方式调用同一 Worker；不要手工跳过归档核验清理热表。

## 积压排查

按数据集查看 `tier="hot"` 的最老时间。若值超过策略表中的天数加两天，检查：

- Worker 是否启用、Cron 是否为 `0 */10 * * * *`（默认每 10 分钟一轮）、时区是否为 `Asia/Shanghai`。
- 每批 500 行和每类最多 20 批的上限是否不足以消化增长量。
- 数据库慢查询、锁等待及热表上的候选索引是否正常。
- 任务、回调的 `lease_owner` 和 `lease_until` 是否异常残留；活跃或有租约记录不能归档。

## 归档容量预算

每类数据的理论处理上限为 `batch-size × max-batches-per-dataset / 调度间隔秒数`。默认 `500 × 20 / 600 ≈ 16.7 行/秒`；实际吞吐还受批次耗时与锁等待影响。按到期步骤行速率计算，不能只用链执行次数：一条执行会生成多条步骤。

观察 `yicore_data_retention_batch_limit_total`、热层最老时间和数据库延迟，再调整 `YICORE_DATA_RETENTION_BATCH_SIZE`、`YICORE_DATA_RETENTION_MAX_BATCHES`、`YICORE_DATA_RETENTION_CRON`。例如每分钟 500 行、最多 10 批的理论上限为 83.3 行/秒；必须先在隔离库验证事务耗时和实时查询 SLO，不能直接据公式扩容生产写负载。超过本轮预算的记录保留在热表，下一轮继续处理；同一批的复制/删除仍在核验事务中完成。

连续触顶时应使实际归档吞吐高于进入待归档范围的行速率，并留出故障后追赶余量；热层保留天数不是硬删除截止时间。默认批次与资源上限保持不变，避免无界循环抢占数据库。

## 分区盘点

在只读会话中盘点五张归档表的分区和行数：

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

`p_future` 是安全网分区。若其中有行，先确认其 `terminal_at` 是否落在尚未预建的月份，再在维护窗口扩展分区。

## 分区扩展

只使用 `REORGANIZE PARTITION p_future` 预建未来月份，绝不通过删除旧分区回收历史。以下模板中的 `PARTITION_NAME` 为目标分区名，`NEXT_MONTH_START` 为目标月份的下月首日；执行前替换这两个占位符：

```sql
ALTER TABLE `yc_exec_log_archive`
REORGANIZE PARTITION `p_future` INTO (
  PARTITION `PARTITION_NAME` VALUES LESS THAN ('NEXT_MONTH_START'),
  PARTITION `p_future` VALUES LESS THAN (MAXVALUE)
);
```

在同一维护窗口为另外三张归档表执行相同边界的操作，并逐表重新查询 `information_schema.partitions` 确认分区结果和 `p_future` 行数。

## 容量、备份与恢复演练

每月记录表数据大小、索引大小、分区增长率、备份窗口和恢复耗时。永久归档需要纳入数据库备份、异地副本和定期恢复演练；验证 backup 包含五张归档表及全部分区，验证 restore 后 `terminal_at` 分区和归档密文字段仍可读取。

恢复演练应在隔离实例完成，至少校验：行数、复合主键、分区边界、密文列与 `archived_at` 时间。不要把测试恢复结果导回生产热表。

## 归档分区与备份

归档分区永久保留是产品承诺：热层保留期不是归档删除期限。五张归档表与热表位于同一数据库实例，由同一套数据库账号与备份体系管理；主密钥加密只覆盖部分列（如 `payload_ciphertext`），不覆盖全部归档字段——执行上下文快照 `context_snapshot` 与事件明细 `detail_json` 为明文列。

数据库备份泄露时，归档中的历史业务载荷随库泄露：执行上下文、事件明细等明文列直接可读；Webhook 入参等 `payload_ciphertext` 密文列虽经交互主密钥加密，但主密钥与备份一同泄露或保管不当时同样可被还原。应加密备份介质、收紧备份访问，并将主密钥与数据库备份隔离存放。

数据主体删除请求按现有能力处理：

- 仍在热表的数据：在到期归档前，可按 `trace_id` 或业务键删除对应热表行（含执行步骤与执行摘要），使其不再进入归档。
- 已进入归档的数据：系统当前没有在线删除接口，也没有按主体批量删除的 API。确需删除时，应以 DBA 流程在维护窗口内按唯一键定位并删除归档行，操作前确认删除范围并留痕，操作后核对行数。

《禁止操作》一节的 DELETE 禁令针对容量治理与运维修复；数据主体删除属于独立的合规流程，不适用该禁令，但同样禁止以 `TRUNCATE`、`DROP PARTITION` 等批量方式执行。

## 单条死信恢复

仅在确有业务恢复需要时恢复一条终态回调或任务。先确认热表中没有相同主键或业务幂等键，再在事务中以显式列名从归档表复制。归档副本保留不变。

```sql
START TRANSACTION;

-- 先确认热表无同 delivery_id 或 delivery_key 冲突。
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

提交后立即调用现有 `POST /api/callback-deliveries/{deliveryId}/redrive` API，使死信进入受控重试流程。不要直接把状态改为 `PENDING`。

## 恢复验证

恢复后确认：

1. `yicore.data.retention.failures` 不再增加。
2. 对应数据集的热层最老记录时间继续推进。
3. `YiCoreDataRetentionFailure`、`YiCoreDataRetentionLag` 和 `YiCoreDataRetentionCountMismatch` 恢复正常。
4. 目标死信的 API 状态和接收端幂等处理符合预期。

## 禁止操作

- 禁止对任何归档表执行 `DELETE`。
- 禁止对任何归档表执行 `TRUNCATE`。
- 禁止对任何归档表执行 `DROP PARTITION`。
- 禁止绕过归档插入、行数核验和事务回滚逻辑直接清理热表。

归档数据为永久审计与故障排查证据；容量治理依赖备份、分区预建和存储扩容，而不是删除历史。

## 系统操作审计查询与恢复

`yc_audit_log` 按 `create_time` 归档，完整保留操作者、目标租户和详情；归档表的 `terminal_at` 等于原 `create_time`，指标标签为 `dataset="audit_log"`。它沿用 `audit-hot-days`，默认 90 天，分区永久保留为默认政策。组件执行在运行前写入的 `STARTED` 记录同样保留，不根据状态猜测业务成功或失败。

`GET /api/system/audit` 同时查询热表与归档表，默认最近 30 天。可传带时区的 ISO 8601 `from` / `until`，区间为左闭右开，单次不超过 31 天；历史查询不受热层截止时间限制。`current` 默认 1，`size` 默认 20、上限 100，排序为时间、ID 降序。租户用户在两层都受相同租户过滤；平台管理员可跨租户读取。查询使用可重复读快照，避免一次查询与批量迁移交错时产生遗漏或重复。

组件执行完成后的审计补写只更新审计记录，不重放业务。补写 journal 位于 `finalization-journal-dir/component-audit`，同样需要持久卷和独立实例目录；七天后失败记录进入该子目录的 `quarantine`。若数据库和 journal 同时不可写，API 仍返回已确定结果，数据库保留 `STARTED`，并产生包含 executionId/auditId 的 ERROR。此时按执行标识核对调用方结果和真实副作用，再补全审计；不要用重复执行业务来修复审计。Windows 目录 fsync 的既有限制仍适用：支持进程重启恢复，不承诺断电持久性。
