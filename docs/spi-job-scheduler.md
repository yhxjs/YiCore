# JobScheduler SPI

**简体中文** · [English](spi-job-scheduler_EN.md)

YiCore 以 `yc_job_trigger` 为调度配置权威源，`JobScheduler` provider 负责把触发器落地到具体调度实现。

## 契约

| 类型 | 职责 |
| --- | --- |
| `JobScheduler` | `schedule`、`update` 返回同步结果；`pause`、`resume` 按任务键控制，`remove` 接收完整触发器规格 |
| `JobTriggerSpec` | 不可变 trigger ID、job key、链、cron、时区、参数、暂停状态和外部 ID |
| `JobHandler` | 到期后进入已发布链执行门面 |
| `JobSyncResult` | `synced`、`failed` 或 `none` |

保存触发器必须提供正整数 `chainId`，服务端按该 ID 校验已发布流程并保存对应编码。执行与授权使用持久化链 ID，客户端不提交 `chainCode`。

## Provider

设置 `yicore.job.provider=none|local|xxl`：

| 值 | 实现 | 适用范围 |
| --- | --- | --- |
| `none` | `NoOpJobScheduler` | 默认禁用调度 |
| `local` | `LocalCronJobScheduler` | 单实例进程内 cron；多实例会重复触发 |
| `xxl` | `XxlJobScheduler` | 同步 XXL Admin，并由 YiCore 执行器接收回调 |

`local` 触发器在保存前校验 cron 和时区；数据库事务提交后才更新进程内计划。应用失败会将 `sync_status` 标为 `FAILED` 并保留错误信息，重试对账会应用最新数据库状态；也可调用 `POST /api/engine/job-trigger/{id}/retry-sync` 立即重试。启动装载会逐条锁定并重读最新状态，避免较早的查询快照重新启用已暂停、删除或改名的计划。改名与删除在新计划成功应用后清理旧计划；事务回滚不会改变现有计划。

## XXL-JOB

保存触发器时，`YcJobTriggerService` 先写入 `yc_job_trigger`，事务提交后再调用 XXL Admin 控制台接口创建、更新、启停或删除任务。同步成功会写入 `xxl_job_id` 和 `SYNCED`；失败保留本地配置并记录 `FAILED` 与错误信息，可通过 `POST /api/engine/job-trigger/{id}/retry-sync` 重试。

同一触发器的同步从读取最新配置到写入结果均持有数据库行锁，编辑、删除与重试也先锁行再读取，防止多个实例的旧请求覆盖新配置。因此，同一触发器的编辑可能等待一次受连接/读取超时限制的 Admin 调用完成；不同触发器分别加锁。本地 provider 的改名和删除同样在事务提交后清理旧 cron 计划，事务回滚保留原计划。

对账器按 `yicore.job.sync.reconcile-delay`（默认 30 秒）执行，每批最多 `batch-size`（默认 100）条：处理 `PENDING`、等待重试的 `FAILED`、超过 `claim-timeout`（默认 60 秒）的 `SYNCING`，并轮转核对未删除的 `SYNCED` 任务。客户端超时不代表 Admin 已终止请求；旧请求迟到写入造成的漂移会在后续核对中按本地最新配置修复。核对先分页读取远端任务，只有配置或启停状态不一致才写入，状态一致时不重复启动任务；读取失败记录为失败并重试，不把错误当成任务缺失。已完成删除的记录不周期重放。

该机制提供最终收敛，不提供数据库与 Admin 间的原子事务：漂移可能短暂存在，恢复时间取决于轮转批次、Admin 可用性和请求延迟。XXL 2.4.x 的普通更新接口不能修改执行模式 `glueType`，远端模式不是 `BEAN` 时同步明确失败，需先在 Admin 恢复正确模式；创建备注 `glueRemark` 不参与周期配置核对。创建请求在返回外部 ID 前超时仍存在远端身份不确定的边界，不能将 `SYNCED` 解释为跨系统恰好执行一次的保证。

执行器使用 `@XxlJob("yicoreChainHandler")` 接收参数，并通过统一 `JobHandler` 执行已发布链。

任务的 `executorParam` 使用版本信封，控制字段与业务参数独立：

```json
{
  "_yicoreExecutorParamVersion": 2,
  "trigger": {"triggerId": 101, "jobKey": "orders", "chainCode": "orders-chain", "chainId": 12, "zoneId": "UTC"},
  "paramsJson": "{\"chainCode\":\"business-value\",\"customerId\":42}"
}
```

`triggerId` 是 `yc_job_trigger.id`，必须为正整数；执行入口按此不可变 ID 读取当前任务及执行用户，`jobKey` 改名或被新任务复用不会改变回调身份。远端任务描述固定为 `yicore-trigger:<triggerId>`，用于外部 ID 尚未回写时的查找和对账。`trigger` 另保存调度侧的 `jobKey`、`chainCode`、`chainId`、`zoneId`，业务 `paramsJson` 作为原始字符串传入 `JobHandler`，保留全部同名字段与原始内容，执行参数与 local provider 一致。信封格式或版本不受支持时执行失败，不会降级为其他链。执行器仅接受版本 2 信封。

执行器日志和 XXL 成功/失败消息仅包含数值 XXL job ID 与受控错误码，不输出业务载荷或异常原始消息；排查执行失败时用该 ID 关联任务。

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

`provider=xxl` 会在启动时校验配置并快速失败：`admin-addresses` 中每个逗号分隔地址都必须是合法 HTTP(S) URI；`admin-username` 和 `admin-password` 必须非空，且禁止使用 `admin/123456`；`job-group` 必须大于 0；执行器 `port` 必须在 0 到 65535 之间；`log-retention-days` 不得低于 3，否则 XXL 不会启动日志清理线程；连接和读取超时必须大于 0。`access-token`、`appname` 与 `executor-handler` 也必须非空。生产环境应限制执行器与 Admin 的网络访问。

`provider=none`（默认值）不会创建或校验 XXL 属性 Bean，因此无需提供 XXL 凭证即可启动。切换到 `xxl` 前必须设置 `YICORE_XXL_ACCESS_TOKEN`、`YICORE_XXL_ADMIN_USERNAME` 和 `YICORE_XXL_ADMIN_PASSWORD`。

默认对接 XXL-JOB 2.4.x 控制台表单接口：`/login`、`/jobinfo/pageList`、`/jobinfo/add`、`/jobinfo/update`、`/jobinfo/remove`、`/jobinfo/start` 和 `/jobinfo/stop`。这些路径可以通过 `yicore.job.xxl.*-path` 覆盖。查询与写操作遇到明确会话失效（401、跳转登录、登录页面或未登录响应）时清除旧 Cookie，登录后最多重试一次；分页查询共用一次刷新额度，普通业务失败直接返回失败。

启动时 `JobTriggerStartupLoader` 加载未暂停记录。对于 XXL provider，它会恢复外部 ID 并重新同步状态；单个同步失败不会阻止应用启动。

## 自定义 Provider

实现 `JobScheduler` 并注册为 Spring Bean，再通过条件配置选择该实现。自定义实现必须：

- 以持久 `triggerId` 识别任务并在回调中保留它，保证重复 schedule/update 幂等；不要把可修改的 job key 当作持久身份。
- 正确实现暂停、恢复和删除。
- 把外部系统错误转换为受控同步结果，不泄露凭证。
- 最终调用 `JobHandler`，不要绕过已发布链执行门面。
