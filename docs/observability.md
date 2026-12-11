# 可观测性与指标出口

YiCore Server 支持 Prometheus 直接抓取和 OpenTelemetry OTLP 导出两种指标出口。默认关闭 OTel SDK，Prometheus 仍可抓取 `/actuator/prometheus` 中的 Micrometer 指标；配置抓取地址时使用实际实例地址和部署路径，并限制指标端点的网络访问范围。

接入 OTLP Collector 时，OpenTelemetry Spring Boot Starter 可将 trace、metric 和 log 发送到 Collector，设置：

```env
OTEL_SDK_DISABLED=false
OTEL_SERVICE_NAME=yicore-server
OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf
```

`OTEL_TRACES_EXPORTER`、`OTEL_METRICS_EXPORTER` 和 `OTEL_LOGS_EXPORTER` 默认均为 `otlp`。Spring MVC、JDBC、Logback/MDC 与 Micrometer 由同一 SDK 关联和导出。Compose 不内置 Collector；`otel-collector` 必须是同一网络中的可解析服务名，或通过环境变量改成实际地址。

全局异常处理器对每个内部 5xx 错误记录一次 `internal error` 诊断，与响应使用相同的 `traceId`。日志包含分类错误码、异常与根因类型、最多 12 个根因栈位置，以及可用时的 SQLState 和数据库错误码；不输出异常消息、SQL、参数或原始 JDBC throwable。持久化错误响应统一为“数据操作失败”，可按 `traceId` 和 `code=PERSISTENCE_FAILED` 查询诊断。

## 关键指标

| Micrometer 名称 | 标签 | 含义 |
| --- | --- | --- |
| `yicore.execution.rejections` | 无 | 异步业务执行被线程池拒绝的累计次数 |
| `yicore.execution.jobs` | `outcome` | 持久化异步任务事件；限定为 `accepted`、`claimed`、`recovered`、`checkpoint_recovered`、`retried`、`dead_lettered`、`cancelled`、`succeeded`、`failed`、`indeterminate`、`claim_failed`、`rejected`；`checkpoint_recovered` 是 `recovered` 中只恢复完整结果交付的子集；`indeterminate` 需人工核对执行结果，`rejected` 包含受理配额和本地 Worker 拒绝 |
| `yicore.execution.jobs.due` | 无 | 当前已到执行时间的 `QUEUED` 任务数 |
| `yicore.execution.jobs.expired_leases` | 无 | 当前租约已过期的 `RUNNING` 任务数 |
| `yicore.callback.delivery.jobs` | `source`、`outcome` | 持久化回调交付事件；来源限定为 `sync`、`async`、`unknown`，结果限定为 `accepted`、`claimed`、`recovered`、`retried`、`delivered`、`dead_lettered`、`redriven`、`unknown` |
| `yicore.callback.delivery.due` | 无 | 当前已到交付时间的 `PENDING` 回调数 |
| `yicore.callback.delivery.expired_leases` | 无 | 当前租约已过期的 `IN_FLIGHT` 回调数 |
| `yicore.callback.delivery.dead_letters` | 无 | 当前 `DEAD_LETTER` 回调数 |
| `yicore.telemetry.failures` | 无 | 遥测注册、记录和任务/回调积压采样失败次数；启动时注册零值，失败不影响业务结果 |
| `yicore.callback.attempts` | `outcome` | 回调 HTTP 尝试，结果限定为 `success`、`non_2xx`、`error` |
| `yicore.callback.deliveries` | `outcome` | 回调最终结果，限定为 `success`、`failed` |
| `yicore.worker.pool.workers` / `idle` / `busy` / `waiting` | `language` | Groovy 与 JavaScript Worker 池容量和等待数 |
| `yicore.registry.reconciliations` | `trigger`、`outcome` | 发布端或监听端 Registry 对账结果 |
| `yicore.chain.publications` | `operation`、`outcome` | 发布或回滚结果 |
| `yicore.auth.login.failures` | `scope=account|address|device|session` | 已记录的管理员密码失败数 |
| `yicore.auth.login.blocks` | `scope=address|device|session` | 地址、设备或会话范围的硬阻断数 |
| `yicore.auth.login.risk.transitions` | `level=elevated|high` | 账户风险首次进入 elevated 或 high 的次数 |
| `yicore.auth.login.unlocks` | `channel=api|startup`、`outcome=success|failure` | JWT API 或启动命令的解锁结果 |
| `yicore.data.retention.rows` | `dataset`、`operation` | 已归档或已清理的行数；数据集限定为 `exec_step`、`callback_delivery`、`execution_job`、`exec_log`、`audit_log`，操作限定为 `archive`、`cleanup` |
| `yicore.data.retention.failures` | `dataset` | 归档批次事务回滚次数；标签只允许五个固定数据集（含 `audit_log`） |
| `yicore.data.retention.oldest.timestamp` | `dataset`、`tier` | 热层或永久归档层中最早终态记录的 Unix 秒；初始无值或成功查询为空表时为 `NaN`，查询失败保留最近成功值；启动后和每轮归档结束后刷新 |
| `yicore.data.retention.oldest.refresh.failures` | `dataset`、`tier` | 最老记录时间查询刷新失败次数，独立于归档批次回滚计数 |

最老时间有值不代表本轮刷新成功，也不能证明值仍然新鲜。按 `dataset`、`tier` 检查 `yicore.data.retention.oldest.refresh.failures` 的增长，并结合 `data retention oldest timestamp refresh failed` 日志判断刷新是否失败；失败前尚无成功值时仍为 `NaN`。

回调尝试、回调交付、Registry 对账和发布均有对应的 duration 直方图，名称为 `yicore.callback.attempt.duration`、`yicore.callback.delivery.duration`、`yicore.registry.reconciliation.duration` 和 `yicore.chain.publication.duration`（注意与复数形式的计数器名不同）。所有自定义标签都是固定枚举，不包含链名、URL、用户或 traceId。

「运行指标」页的规则命中表调用 `GET /api/engine/metrics/decision-rules`，按固定流程/组件版本、节点和规则编号统计命中数、选中数、评估次数、选中率及结果码分布。可按时间、执行模式、逻辑环境和流程筛选；查询同时读取热事件和归档事件，并分别检查流程可读权限与组件实现查看权限。命中解释由 `DECISION_EVALUATED` 轨迹事件提供，只暴露稳定规则编号、静态命中原因、结果码和命中策略；不包含规则输入值，公开事件详情沿用字段敏感度与资源权限投影。流程版本抽屉的影子执行使用同样的脱敏步骤数据，只返回比较状态和汇总结果，不写入正式执行日志或触发外部调用。

## 登录保护与解锁

`YiCoreLoginRiskHigh` 在五分钟内出现 high 风险转换时告警。先检查同一时间窗口中的 `login_risk_transition` 摘要日志、可信代理配置和流量来源；风险等级告警与账户临时硬锁是不同信号：默认累计 100 次失败后，该账号所有地址的新登录都会在密码校验前返回 429，已有 JWT 继续有效。先限制异常来源，避免仅提高锁定阈值或反复解锁掩盖攻击；默认 15 分钟固定窗口到期可恢复，必要时按下述流程解锁。

仍有有效管理员 JWT 时，向 `POST /api/auth/login-protection/unlock` 发送 `{"reason":"INC-EXAMPLE"}`。目标与操作者均为当前已认证管理员，原因必填且只写工单或事件编号。完全失去有效 JWT 时，停止正常实例并执行：

```text
java -jar yicore-server.jar \
  --yicore-unlock-login=admin \
  --yicore-unlock-login-reason=INC-EXAMPLE \
  --yicore.security.allow-login-protection-unlock=true
```

启动兜底默认关闭，完成后必须恢复为关闭状态。每次尝试都会产生 `login_protection_unlock` 结构化审计，包含渠道、结果、清洗原因和摘要化主体；失败使用固定原因枚举，不记录异常消息。解锁只轮换登录保护代际，不撤销 JWT，也不扫描或删除 Redis 键。

未启用 Redis 时，失败窗口与代际只在当前 JVM 有效；多实例部署必须使用共享 Redis，API 或启动命令的解锁才会立即作用于所有实例。处置后验证原被阻断范围可以重新进入密码校验、`yicore.auth.login.unlocks` 只增加一次、失败计数停止异常增长且 `YiCoreLoginRiskHigh` 恢复。

## 持久回调交付

Webhook 请求提供 `callbackPath` 时会向 MySQL `yc_callback_delivery` Outbox 写入加密回调信封；异步请求必须提供该路径，同步请求可以省略。执行终态不等待 HTTP 回调。Worker 使用数据库租约完成 `PENDING -> IN_FLIGHT -> PENDING | DELIVERED | DEAD_LETTER` 状态迁移；人工重排是唯一允许的 `DEAD_LETTER -> PENDING` 迁移。

每次 HTTP 尝试都携带稳定的 `X-YiCore-Delivery-Key`，接收方应使用该值幂等消费。同一交付的重试和人工重排沿用相同键。

JWT 保护的运维接口如下：

- `GET /api/callback-deliveries/by-execution/{execId}` 查询脱敏交付状态。
- `POST /api/callback-deliveries/{deliveryId}/redrive` 将死信按当前重试上限重新排队。

查询结果不包含加密载荷、回调路径、Consumer、交付键或租约拥有者。并发状态变化会使重排返回冲突，不会重复排队。

## 告警与处置

`YiCoreTelemetryFailures` 检测最近五分钟遥测失败计数增长，持续两分钟后告警。执行任务和回调的五个积压指标查询失败时仍返回 `NaN`，不会伪装为零；同一实例每分钟最多输出一条 `telemetry measurement failed` 警告，仅包含指标名/操作和异常类型，不记录 SQL、参数或异常原文。检查对应指标、数据库查询权限和超时，再验证采样恢复为实际数值、失败计数停止增长；最近失败移出五分钟窗口后告警解除。此告警与采集管道缺失告警互补，不能把其他指标仍可导出理解为积压采样正常。

示例 Prometheus 规则位于 [`alerts/yicore-alerts.yml`](alerts/yicore-alerts.yml)。Collector 导出到其他后端时，应保持相同阈值并按后端的指标命名规则转换。规则使用 Prometheus 命名：Micrometer 点分名转为下划线，计数器追加 `_total` 后缀，例如 `yicore.execution.jobs` 导出为 `yicore_execution_jobs_total`。规则需要对应指标进入规则评估后端，既可以来自 Prometheus 直抓，也可以来自 Collector 转发；直抓不依赖 OTel SDK 或 Collector。

首条 `YiCoreMetricsAbsent` 使用 `absent(yicore_execution_jobs_total)` 检测未观测到执行指标的状态，不能据此单独判定 SDK 或 Collector 故障。先确认实际采集拓扑：直抓时检查目标 `up`、抓取地址、网络、路径和端点响应；OTLP 时再检查 SDK 是否启用、Exporter、Collector 接收与转发、后端指标名。指标确实断流时，依赖这些序列的其他告警无法可靠评估；多实例还需检查各目标 `up`，因为全局 `absent` 不能发现仅部分实例失联。

数据保留的操作步骤、专项告警、永久归档分区维护和恢复限制见[数据保留运行手册](data-retention-runbook.md)。

- 执行拒绝：收到 HTTP 429 时，检查全局及 Consumer 的 QUEUED/RUNNING 积压与 `yicore.execution.async.max-pending-jobs`、`max-pending-jobs-per-consumer`，降低提交速率并等待任务完成/取消；重试使用同一业务幂等键和新加密信封。`rejected` 也包含本地 Worker 拒绝，此时检查 `ycExecuteExecutor` 的 active、queued 与 queue remaining；被拒绝的已领取任务会回到 Outbox。按消费能力和存储预算设置上限，各实例保持一致，不应仅靠持续提高上限处置积压。
- 执行结果不确定：`yicore.execution.jobs{outcome="indeterminate"}` 增长时，按执行标识核对原业务副作用与执行日志，确认结果前不要自动重试业务动作。
- 终态补写日志损坏：将 `Corrupt finalization journal entry quarantined` 和 `Unable to quarantine corrupt finalization journal entry` 的 ERROR 日志纳入告警；检查对应实例的 `yicore.execution.finalization-journal-dir/quarantine`，保留原文件并人工核对补写结果。隔离失败时原文件仍留在 journal 根目录。
- 组件审计补写：`Component audit completion deferred` 表示结果已返回、审计正在补写；恢复文件在 `finalization-journal-dir/component-audit`。将 `Component audit journal unavailable` 和 `Component audit completion not queued` ERROR 纳入告警，按 executionId/auditId 核对数据库 `STARTED` 记录、调用方结果及业务副作用，人工修复审计时禁止重放业务。该子目录的损坏/过期隔离按同一 journal 流程处置。
- 终态补写文件尾随内容：即使首个 JSON 对象合法，后续 JSON 或垃圾数据也视为损坏；恢复时隔离完整原文件。删除和过期隔离不会只凭首个对象继续操作，解析失败时保留原文与计数，交由后续恢复和人工核对。
- 终态补写超过七天：系统仍先尝试写回数据库；成功才清理 journal，失败则原子移动到同目录 `quarantine/*.expired` 并记录 `Expired finalization journal entry quarantined` ERROR，不删除结果。隔离失败会保留根目录文件并退避重试，关注 `Execution finalization quarantine failed` 日志。隔离文件不自动重试或删除，应监控隔离目录大小和磁盘余量。
- 过期终态人工恢复：停止该实例或暂停新执行，备份隔离文件并按其中的 `traceId` 核对数据库执行终态和真实业务副作用，禁止重新执行业务动作代替终态补写。修复数据库故障后，仅在 journal 根目录没有同名、更新结果时，将已核实的 `.json.<UUID>.expired` 文件恢复为原 `<SHA256(traceId)>.json` 名称并启动实例；内容和完成时间保持不变。系统会再尝试补写，仍失败则重新隔离。确认数据库终态与原结果一致后记录处置结论，按备份保留政策清理人工副本；不要覆盖现有 journal 或批量删除未经核对的隔离结果。
- 回调 Outbox 积压：结合 `delivery.due` 与 `delivery.jobs` 判断本机并发是否不足、轮询是否停止或下游是否持续超时。
- 回调租约过期：检查实例异常退出、执行池阻塞和租约/心跳配置；恢复计数增长时先修复实例稳定性。
- 回调死信：按错误码和最后 HTTP 状态定位永久错误或重试耗尽，修复下游后通过重排 API 恢复，不要直接修改数据库状态。
- 回调高失败率：按 trace 日志确认目的端状态和时延；不要盲目提高重试次数，先隔离慢目的端或降低回调超时。
- Worker 等待：按 `language` 确认热点，检查 Worker 启动失败和资源限制，再调整对应语言池容量。
- Registry 对账失败：检查数据库和 Redis 连通性及同一资源的 revision；恢复后触发一次权威数据库对账。
- 登录风险升高：检查摘要日志、可信代理链和来源分布，确认攻击后再按上节流程解锁；核对账户硬锁阈值与窗口，不要只增加锁定强度。
- 发布高延迟或失败：使用关联 trace 定位校验、数据库事务或 Registry 刷新阶段，确认成功前不要重复发布。
- 数据保留失败、积压或归档/清理行数不一致：先按 `dataset` 查失败计数和最老时间，再遵循运行手册排查数据库、锁等待或重复归档键；归档层不做删除式“修复”。

处理结束后应确认告警恢复、相关失败计数不再增长，并保留 trace 与时间窗口用于复盘。
