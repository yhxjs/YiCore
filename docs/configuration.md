# YiCore 配置参考

**简体中文** · [English](configuration_EN.md)

配置采用 Spring Boot 松散绑定，YAML 键可转换为大写下划线环境变量。仓库中的 `application.yml` 面向本地开发，生产部署必须显式覆盖凭证和安全开关。

## 服务与身份

| 配置 | 仓库默认值 | 说明 |
| --- | --- | --- |
| `server.port` | `8714` | HTTP 端口 |
| `server.forward-headers-strategy` | `none` | 保留原始连接地址；必须保持 `none`，避免 Spring 在可信代理校验前采信转发头 |
| `yicore.security.trusted-proxies` | 空 | 通过 `YICORE_TRUSTED_PROXIES` 指定可信代理 CIDR；Compose 默认 `172.16.0.0/12`，生产应收紧为真实代理地址 |
| `yicore.security.login-protection.max-failures` | `5` | 每账号下地址、有效设备或会话的失败阈值；只阻断对应范围 |
| `yicore.security.login-protection.window-minutes` | `15` | 账号与范围失败计数的固定窗口分钟数 |
| `yicore.security.login-protection.account-lock-failures` | `100` | 跨来源累计失败达到阈值时，临时阻断该账号所有新登录；已有 JWT 不失效，可等待窗口到期或按下述流程解锁 |
| `yicore.security.login-protection.source-max-requests` | `30` | 单个来源每个窗口允许进入密码校验的请求数，成功和失败均计数；`YICORE_LOGIN_SOURCE_MAX_REQUESTS` |
| `yicore.security.login-protection.source-window-seconds` | `60` | 来源请求固定窗口秒数；`YICORE_LOGIN_SOURCE_WINDOW_SECONDS` |
| `yicore.security.login-protection.max-concurrent` | `4` | 单实例最多同时处理的密码校验请求；超额立即返回统一 HTTP 429，无等待队列；`YICORE_LOGIN_MAX_CONCURRENT` |
| `spring.datasource.url` | 本地 `yicore` MySQL | JDBC URL |
| `spring.datasource.username` | `yicore` | 数据库用户 |
| `spring.datasource.password` | 无默认值 | 必须通过 `YICORE_DB_PASSWORD` 提供 |
| `yicore.security.jwt-secret` | 无默认值 | 必须通过 `YICORE_JWT_SECRET` 提供 |
| `yicore.security.jwt-expire-ms` | `86400000`（24 小时） | JWT 与会话 Cookie 有效期（毫秒），范围 1 毫秒–30 天；通过 `YICORE_JWT_EXPIRE_MS` 覆盖，Compose 同样支持 |
| `spring.lifecycle.timeout-per-shutdown-phase` | `40s` | 优雅停机总超时；通过 `YICORE_SHUTDOWN_TIMEOUT` 覆盖，需覆盖执行器/回调的 shutdown-grace-ms（默认 30s） |
| `yicore.security.allow-reset-admin` | `false` | 管理员重置默认关闭，仅在明确维护操作时开启 |
| `yicore.security.allow-login-protection-unlock` | `false` | 一次性登录保护解锁默认关闭；仅在失去有效管理员 JWT 时临时开启 |
| `yicore.redis.enabled` | `false` | 启用 Redisson 缓存、共享登录保护预算、同步 Webhook 幂等存储和 Registry 对账；关闭时幂等存储使用 MySQL |
| `yicore.redis.address` | `redis://127.0.0.1:6379` | Redis 地址 |

浏览器中点击、移动/拖拽、输入或滚动会调用 `POST /api/auth/refresh` 续期，每个标签页最多每 5 分钟一次。服务端校验未过期、未吊销且账户仍启用的会话后，将 JWT 与 HttpOnly Cookie 重新设为 24 小时（或配置值），不在响应体暴露令牌。权限轮询、隐藏的标签页和闲置页面不会续期；没有后续操作时，会话在最后一次成功续期后到期。退出、密码修改和账户停用仍使会话失效，续期不会改变 `token_version`。临时网络故障后，下一次操作至少间隔 1 分钟再重试；已过期会话需要重新登录。自定义有效期应大于前端 5 分钟续期间隔。

登录保护的一次性启动解锁由 `YICORE_ALLOW_LOGIN_PROTECTION_UNLOCK` 控制。原因必填，且只应填写工单或事件编号，不得包含密码、令牌或其他秘密。停止正常实例后执行：

```text
java -jar yicore-server.jar \
  --yicore-unlock-login=admin \
  --yicore-unlock-login-reason=INC-EXAMPLE \
  --yicore.security.allow-login-protection-unlock=true
```

命令成功轮换该管理员的登录保护代际后退出 0；开关关闭、参数无效、账户停用或存储失败时留下失败审计并退出 1，不继续启动 Web 服务。执行后立即将开关恢复为 `false`。

Compose 将 server 的 8714 端口默认绑定到宿主机回环地址，外部访问应经由内置 nginx（8521）。`server.forward-headers-strategy: none` 保留真实 TCP peer；只有 peer 属于 `yicore.security.trusted-proxies` 时才解析 `X-Forwarded-For`，从右向左跳过可信代理并取第一个非可信地址。标准 `Forwarded` 不参与解析。来自非可信 peer 的来源与协议转发头均忽略；可信 peer 提交单值 `X-Forwarded-Proto: https` 才恢复 HTTPS 请求语义，Cookie 的设置、退出清理和无效会话清理使用同一判定。生产 TLS 仍必须显式配置 `YICORE_COOKIE_SECURE=true`。

内置 nginx 按单层公开入口部署：覆盖 `X-Forwarded-For` 为其连接来源、`X-Forwarded-Proto` 为自身协议，并清除客户端的 `Forwarded`、`X-Forwarded-Host`、`X-Forwarded-Port` 与 `X-Forwarded-Prefix`。外部多层代理可向后端提供经过清理的完整 XFF 链，但必须逐跳收紧可信 CIDR；若外层代理位于内置 nginx 前，应另行配置 nginx 的 `set_real_ip_from`、`real_ip_header` 和 `real_ip_recursive`，仅信任真实外层代理并让 `$remote_addr` 恢复客户端来源。TLS 终止在外层时需保持生产 Secure Cookie 显式配置，不应直接透传客户端协议头。

来源请求预算独立于账号失败保护，换用户名、成功登录或账号解锁均不会清空来源窗口；窗口到期自动恢复。Redis 开启时沿用 Redis 原子计数与 TTL，多个实例共享来源预算；关闭时计数只对本 JVM 生效且容量有界。密码计算并发许可始终限于本实例，所有成功、认证失败及服务异常路径均释放许可。三个资源准入配置必须为正数，否则启动失败；应结合实际 CPU 与管理员访问量调整。

账号失败预算以数据库查询实际命中的存储用户名为准：数据库排序规则认为等价的大小写、重音或 Unicode 组合形式共享账号及地址/设备/会话预算。登录保护解锁与目标审计也解析到同一存储用户名，启动命令可使用数据库等价别名。账号保护检查在查询后、BCrypt 计算前执行，来源预算与并发许可在查询前执行。

自助改密 `POST /api/auth/password` 与登录共用 `max-concurrent` 实例密码计算许可；另按已认证用户 ID 计数，默认每个 `window-minutes` 窗口最多 `max-failures` 次尝试（5 次 / 15 分钟）。该预算独立于登录失败计数和解锁代际，成功、密码错误及容量拒绝均不重置窗口，Redis 开启时跨实例共享。管理员创建用户与重置密码按操作者 ID 共用独立的 `source-max-requests` / `source-window-seconds` 预算（默认 30 次 / 60 秒），切换目标账号不会重置预算。所有密码计算在管理写事务之前完成；短事务内重新鉴权并复核账号状态，避免计算期间的吊销或并发修改被覆盖。

## 交互与数据源主密钥

`YICORE_INTERACTION_MASTER_KEY` 与 `YICORE_DATASOURCE_MASTER_KEY` 是两个相互独立、不可互换的 AES-256-GCM 主密钥（均为 Base64 编码的 32 字节）：

- 交互主密钥用于加密异步执行载荷、加密回调信封与交互密钥材料。
- 数据源主密钥用于数据源连接配置的加密存储。

留空时应用可以启动，对应功能在启动期不报错，但运行期 fail-closed：任何加解密操作抛出 `REGISTRY_UNAVAILABLE`，错误文案为“`YICORE_INTERACTION_MASTER_KEY` 未配置”或“`YICORE_DATASOURCE_MASTER_KEY` 未配置”，没有明文回退。两个加密器各自只使用一个主密钥，没有双密钥读取或自动重加密轮换接口；未经密文迁移直接更换密钥，会使当前实例无法解密旧密文。使用前离线备份密钥与数据，保留旧密钥可支持受控恢复；轮换必须先在隔离环境验证密文迁移与恢复方案，步骤见[凭证轮换手册](secret-rotation-runbook.md)。

## Webhook 入站限制

| 配置 | 仓库默认值 | 说明 |
| --- | --- | --- |
| `yicore.interaction.max-webhook-request-bytes` | `1048576`（1 MiB） | 在 JSON 解析、认证和解密前限制加密 Webhook 请求体，超限返回 HTTP 413；由 `YICORE_WEBHOOK_MAX_REQUEST_BYTES` 覆盖 |
| `yicore.interaction.allowed-clock-skew` | `5m` | 加密 Webhook 时间戳允许的双向时钟偏差；必须非负 |
| `yicore.interaction.nonce-ttl` | `11m` | 防重放 nonce 的数据库保留时间；必须至少为时钟偏差的两倍再加 1 秒，否则启动失败；时间长度还必须可转换为微秒 |

内置 UI nginx 在 `/api/webhook/` 与应用共享 `YICORE_WEBHOOK_MAX_REQUEST_BYTES`（默认 1 MiB），在 `/api/engine/` 共享 `YICORE_ENGINE_MAX_BODY_BYTES`（默认 5 MiB），其余 `/api/` 保留 1 MiB。Compose 同时传入两端，镜像启动时将模板渲染到可写 tmpfs；大小配置必须为 1–2147483646 的整数字节数。调整环境变量后需同时重建两端容器，单独修改 Spring 属性不会更新代理。加密信封还会在认证前限制 `version`、`nonce`、`encryptedKey`、`iv`、`bizData` 和 `sign` 的字符长度，超限返回 HTTP 400。

## 引擎控制台请求体

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `yicore.engine.max-body-bytes` | `5242880` | `/api/engine/**` 请求体上限（字节，`YICORE_ENGINE_MAX_BODY_BYTES`）；声明长度与实际读取字节数均受限，分块请求同样在解析前返回 413；范围 1–2147483646 |

## 出站 HTTP

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `yicore.http.max-response-bytes` | `1048576`（1 MiB） | HTTP 数据源的最大响应体；加密回调丢弃响应体 |

HTTP 数据源和加密回调使用同一出站传输策略：HTTP 数据源仅允许 HTTP(S) 默认端口（80/443），加密回调仅允许 HTTPS 的 1-65535 端口；DNS 只解析一次并将连接固定到校验通过的公网地址集合，禁用代理和重定向，并统一执行连接与整次请求超时。

HTTP 数据操作按 JSON 解析响应，操作定义不接受 `responseType` 字段。响应必须是一个完整 JSON 文档；损坏 JSON、HTML 错误页、尾随垃圾或第二个 JSON 文档会产生不可重试的执行错误，空响应返回 `null`。可通过 `definition.responsePath` 选择响应中的字段，再按输出契约返回公开数据。

## 数据源执行限制

MySQL 数据操作的 `definition.maxRows` 可设为 1 至 1000，默认 1000；查询超过上限时返回错误，不截断结果。单列默认及硬上限为 1 MiB，总结果默认及硬上限为 2 MiB；`maxColumnBytes` / `maxResultBytes` 只允许降低预算，超限会在读取期间拒绝。`single=true` 只接受零行或一行，返回 `null` 或完整行对象，多行报错。MySQL 使用按行流式结果，驱动仍可能缓存当前单行报文；详见 [SQL 结果预算](sql-result-budgets.md)。

连接测试和数据操作真实预览向连接器传入 3 秒执行预算，MySQL 按此设置 SQL 查询超时。HTTP 数据操作的 `definition.timeoutMs` 默认为 5000、最大 10000，分页与重试共用这份累计预算，运行时还受流程剩余执行预算约束。

SQL 数据源通过 SQL AST 校验最外层必须是查询；普通、递归与多 CTE 的 `SELECT` 可用，CTE 后接 `UPDATE`、`DELETE` 等写语句在访问数据库前被拒绝。

## Runtime 与脚本 Worker

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `yicore.runtime.enabled` | `true` | 启用发布链与组件试跑；关闭后保留创作/编译能力，执行端点返回 HTTP 503 |
| `yicore.runtime.worker-mode` | `PROCESS` | `PROCESS` 或需要自定义启动器的 `CONTAINER` |
| `yicore.runtime.worker-java-executable` | 当前 JVM 的 `java` | Worker Java 可执行文件 |
| `yicore.runtime.worker-jar` | `yicore-script-worker/target/yicore-script-worker.jar` | Worker jar |
| `yicore.runtime.worker-temp-root` | 系统临时目录下的 `yicore-script-workers` | Worker 工作目录根路径 |
| `yicore.runtime.worker-max-heap-mb` | `128` | 进程 Worker 最大堆 |
| `yicore.runtime.worker-environment-allowlist` | 空集合 | 允许传入 Worker 的环境变量名（Windows 下 `SystemRoot` 为 OS 必需值，始终放行） |
| `yicore.runtime.worker-pool.max-workers-per-language` | `4`（Compose 为 `1`） | 每语言 Worker 进程上限（`YICORE_WORKER_MAX_PER_LANGUAGE`）；需同时评估内存与 CPU 后调大，否则脚本节点排队并在 5s queueTimeout 失败 |
| `yicore.runtime.container-image` | `yicore-script-worker:latest` | 容器模式镜像 |
| `yicore.runtime.container-memory-bytes` | `268435456` | 容器内存上限 |
| `yicore.runtime.container-cpu-limit` | `1.0` | 容器 CPU 上限 |
| `yicore.runtime.container-pids-limit` | `64` | 容器 PID 上限 |
| `yicore.runtime.container-tmpfs-bytes` | `16777216` | 容器临时文件系统上限 |

生产 Server 镜像固定使用 GraalVM Community 25.6.5.1 (JDK 25.0.5.1)，与 `org.graalvm.polyglot:js-community:25.6.5.1` 匹配，为 JavaScript Worker 提供 Graal 编译器。源码构建仍使用 JDK 21。若在容器外使用 `PROCESS` 模式，`yicore.runtime.worker-java-executable` 必须指向 GraalVM Community 25.6.5.1 (JDK 25.0.5.1) 的 `java`/`java.exe`，或提供与 GraalJS 25.6.5.1 兼容 JVMCI 编译器的等价运行时；普通 OpenJDK 安装不包含所需的 LibGraal 编译器。可通过启动参数 `--yicore.runtime.worker-java-executable=YOUR_GRAALVM_JAVA_EXECUTABLE` 为两种语言的 Worker 指定独立 JVM，不必改变 Maven 的构建 JDK。

默认 2 GiB Compose 容器中 Server 使用 `-Xms128m -Xmx512m`，每语言最多 1 个活跃 Worker、每 Worker 堆 128 MiB。启动器把正在回收但尚未退出的进程计入总准入上限，最多为每语言上限的 4 倍（默认 4 个）。按最坏准入数，Server 与 Worker 堆合计上限 1 GiB，余量供元空间、Graal 编译、线程栈、驱动和 tmpfs 使用；这不是 RSS 上限或吞吐承诺。提高 `YICORE_WORKER_MAX_PER_LANGUAGE` 或 `YICORE_RUNTIME_WORKER_MAX_HEAP_MB` 前必须调整容器预算并在实际镜像运行双语言容量验证，见 [Worker 容量验收](worker-capacity.md)。

## 健康探针

- 存活探针：`GET /actuator/health/liveness`，只表示 JVM 进程可继续运行。
- 就绪探针：`GET /actuator/health/readiness`，聚合数据库、Runtime Registry、Scheduler 与 Worker 池状态。
- Runtime 被显式禁用时，Registry 与 Worker 贡献器报告已禁用但不阻塞只读/创作流量。

OpenTelemetry 三信号、关键运行指标和告警规则见 [OpenTelemetry 可观测性](observability.md)。

## Registry

| 配置 | 仓库默认值 | 说明 |
| --- | --- | --- |
| `yicore.registry.cluster-sync.enabled` | `false` | 启用 Redis Registry 对账；多实例应开启 |
| `yicore.runtime.registry-reconcile-delay-ms` | `30000` | Registry 与数据库的全量对账间隔 |


## 执行、幂等与回调

异步任务先将完整业务结果加密写入 `result_ciphertext`，再保存执行终态日志。恢复只使用完整检查点；已有执行证据但缺少检查点时转为 `INDETERMINATE`，交由人工对账。终态日志尚未确认时，轨迹状态为 `INCOMPLETE`，正常收尾后更新为实际状态。

异步任务信封、结果检查点和回调信封解密后必须是单个非空 JSON 对象。顶层 `null`、尾随 JSON 或垃圾数据均按载荷错误处理，不触发业务或回调。结果允许 `data=null`，高精度 JSON 小数按原精度恢复。

MySQL 幂等记录（Redis 关闭时由 MySQL 后端管理）和交互 nonce 的过期清理每批最多 1000 行、每轮最多 100 批，批次独立提交。不足一批时结束，达到预算时告警并留待下轮处理；清理周期分别为 1 小时和 5 分钟。

终态写库失败时，实际结果写入本机持久化 journal，跨重启重试。每个实例使用独立的私有可写目录；Compose 已挂载持久卷。Journal 最多容纳内存队列容量的 16 倍条目（默认 16,384 条），执行前预留容量并计入在途执行。容量耗尽时，在运行业务和插入 RUNNING 记录前返回 `PERSISTENCE_FAILED`；补写成功后释放容量。

自动重试期限从 `completedAt` 起算，默认为七天，重启和重试不延长。到期仍尝试最终补写；失败后将结果移入 `quarantine` 并告警，保留给人工恢复。隔离失败时保留原文件并退避重试，处置方法见[可观测性](observability.md)。

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `yicore.execution.finalization-journal-dir` | `./data/finalization` | 终态补写 journal 目录；组件审计使用其中的 `component-audit` 子目录；使用 `YICORE_EXECUTION_FINALIZATION_JOURNAL_DIR` 覆盖，生产环境必须挂载持久卷 |
| `yicore.execution.async.core-pool-size` | `4` | 持久化异步 Worker 本地执行池核心线程数 |
| `yicore.execution.async.max-pool-size` | `16` | 持久化异步 Worker 本地执行池最大线程数 |
| `yicore.execution.async.queue-capacity` | `200` | Worker 本地执行池有界队列容量；任务真相仍在 MySQL Outbox |
| `yicore.execution.async.max-pending-jobs` | `10000` | 跨实例全局 QUEUED/RUNNING 任务上限；受理与死信重入队在数据库锁内检查，满载返回 429，不写新任务 |
| `yicore.execution.async.max-pending-jobs-per-consumer` | `1000` | 每 Consumer 的 QUEUED/RUNNING 上限；均须为正整数，各实例必须使用相同值，已受理幂等重放不消耗新配额 |
| `yicore.execution.async.thread-name-prefix` | `yicore-exec-` | 线程名前缀 |
| `yicore.execution.async.max-attempts` | `3` | 新受理任务记录的最大处理次数 |
| `yicore.execution.async.backoff-ms` | `5000,30000,300000` | 按已完成尝试次数选择的重试退避序列 |
| `yicore.execution.async.lease-duration-ms` | `60000` | Worker 领取任务后的数据库租约时长 |
| `yicore.execution.async.heartbeat-delay-ms` | `20000` | 本实例续租本地活跃任务的周期 |
| `yicore.execution.async.poll-delay-ms` | `1000` | 到期任务轮询间隔 |
| `yicore.execution.async.recovery-delay-ms` | `10000` | 过期租约恢复扫描间隔 |
| `yicore.execution.async.shutdown-grace-ms` | `30000` | 停止领取后等待本地任务完成的最长时间 |
| `yicore.execution.idempotency.ttl-hours` | `24` | 幂等记录 TTL |
| `yicore.webhook-idempotency.cleanup-delay-ms` | `3600000` | 过期幂等行的定时清理间隔（仅 `yicore.redis.enabled=false` 的 DB 后端使用，表 `yc_webhook_idempotency`） |
| `yicore.execution.idempotency.fail-open` | `false` | 业务完成后的幂等结果保存失败是否放宽；受理读取/占位始终拒绝故障，见下文 |
| `yicore.execution.callback.thread-name-prefix` | `yicore-callback-` | 持久回调 Worker 线程名前缀 |
| `yicore.execution.callback.worker-threads` | `2` | 单次 HTTP 回调尝试的专用执行线程数 |
| `yicore.execution.callback.max-in-flight` | `100` | 本实例最多同时持有的回调交付数；达到上限时暂停领取，记录仍保留在 MySQL Outbox |
| `yicore.execution.callback.connect-timeout-ms` | `3000` | 回调连接超时 |
| `yicore.execution.callback.read-timeout-ms` | `5000` | 回调读取超时 |
| `yicore.execution.callback.max-attempts` | `3` | 新回调交付记录的最大 HTTP 尝试次数 |
| `yicore.execution.callback.backoff-ms` | `1000,5000,15000` | 按已完成尝试次数选择的持久化重试退避序列 |
| `yicore.execution.callback.lease-duration-ms` | `60000` | Worker 领取回调后的数据库租约时长 |
| `yicore.execution.callback.heartbeat-delay-ms` | `20000` | 本实例续租活跃回调的周期，必须小于租约时长 |
| `yicore.execution.callback.poll-delay-ms` | `1000` | 到期回调轮询间隔 |
| `yicore.execution.callback.recovery-delay-ms` | `10000` | 过期回调租约恢复扫描间隔 |
| `yicore.execution.callback.shutdown-grace-ms` | `30000` | 停止领取后等待本地回调完成的最长时间 |
| `yicore.execution.unknown-grace-ms` | `300000` | UNKNOWN 对账宽限期 |
| `yicore.execution.unknown-reconcile-batch-size` | `100` | 单次对账数量 |

幂等后端随 Redis 开关选择：开启时使用 Redis，关闭时使用 MySQL 表 `yc_webhook_idempotency`；两者均提供跨实例幂等保护。同步 Webhook 一旦开始业务执行，回调入队或幂等结果写入失败都不会删除原幂等占位。同一键重试只返回原 `execId`、`traceId` 和现有状态，不会重新执行业务。回调入队失败且状态写入成功时返回 `INDETERMINATE`；若状态写入也失败，保留 `ACCEPTED` 占位。应先核对执行日志与回调 Outbox，再处理缺失的回调；重新提交业务或更换幂等键可能重复副作用。幂等保护只覆盖配置的 TTL，外部写操作仍应使用稳定的下游幂等标识；受理读取/占位失败始终拒绝执行；显式 `fail-open` 仅放宽业务完成后的结果保存失败处理。

同步 Webhook 在业务运行前发生准备失败（如链不存在、禁用、未发布、输入校验或准备持久化失败）时，仅当实际执行门面确认业务尚未开始，才按原 `execId` 所有者条件将占位完成为 `FAILED`。首个请求保留原始错误，同键重试回放 `FAILED`，不会自动重新执行；确认未发生业务副作用后，重新尝试应使用新的业务请求/幂等键。业务已开始或阶段未知时继续保留占位；若失败终态本身无法写入，也保留原占位，不覆盖其他执行的新占位。

终态写入只允许仍存活、状态为 `ACCEPTED`/`PENDING` 且 `execId` 相同的占位，并原子刷新 TTL。占位过期、缺失、被其他执行重新占用或已终结时，完成操作抛出幂等存储异常；迟到的旧执行不能覆盖新快照。Redis 以完整 JSON 比较并交换，避免 Lua 数值精度影响 BIGINT 执行 ID；MySQL 使用条件更新。

Redis 幂等快照必须是单个 JSON 对象；空字符串、空白、JSON `null` 或尾随第二个 JSON 值均视为损坏记录，不能当作键不存在或继续使用首个值。重放记录的状态缺失或空白时直接拒绝，不自动补成 `ACCEPTED`。当前存储包装路径会阻止此类读取失败触发业务执行，包括启用 `fail-open` 时；原记录保留供排查。

加密回调没有 `yicore.execution` 下的主机白名单配置。具有 Consumer 管理权限的管理员为调用方登记无路径的 HTTPS `callbackOrigin`，请求只能提供受限的相对 `callbackPath`。生产环境仍须通过 DNS 策略和基础设施出站网络规则限制回调目标。

`application.yml` 将以上回调设置映射到 `YICORE_CALLBACK_THREAD_NAME_PREFIX`、`YICORE_CALLBACK_WORKER_THREADS`、`YICORE_CALLBACK_MAX_IN_FLIGHT`、`YICORE_CALLBACK_CONNECT_TIMEOUT_MS`、`YICORE_CALLBACK_READ_TIMEOUT_MS`、`YICORE_CALLBACK_MAX_ATTEMPTS`、`YICORE_CALLBACK_BACKOFF_MS`、`YICORE_CALLBACK_LEASE_DURATION_MS`、`YICORE_CALLBACK_HEARTBEAT_DELAY_MS`、`YICORE_CALLBACK_POLL_DELAY_MS`、`YICORE_CALLBACK_RECOVERY_DELAY_MS` 和 `YICORE_CALLBACK_SHUTDOWN_GRACE_MS`。

### Webhook 受理一致性

`yicore.interaction.max-webhook-request-bytes` 在应用启动时限制为 `1..2147483646`，避免零/负数和读取 `limit + 1` 溢出；默认为 1 MiB。

同步幂等后端随 Redis 开关选择，但两种部署都依赖 MySQL 的 `yc_execution_admission` 互斥锁进行跨模式检查；锁只覆盖受理与占位，不覆盖业务执行。受理状态读取、互斥锁或占位异常始终拒绝执行，`yicore.execution.idempotency.fail-open=true` 不能绕过这道检查，也不能绕过跨模式 409；该选项仅放宽执行完成后的结果保存失败处理（响应标记 `idempotencyBypassed`），不代表新的请求可在存储故障时无占位启动。

## 数据保留与永久归档

归档 Worker 按 `yicore.data-retention.cron`（默认每 10 分钟）运行，默认时区为 `Asia/Shanghai`，将满足终态条件的热数据完整复制至按月分区的归档表，再在同一事务中核验并清理热层。归档表永久保存，保留期只适用于热表。详细排障、恢复与分区维护步骤见[数据保留运行手册](data-retention-runbook.md)。

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `yicore.data-retention.enabled` | `true` | 是否执行归档；关闭时不进行任何归档或热表清理 |
| `yicore.data-retention.cron` | `0 */10 * * * *` | Spring Cron，默认每 10 分钟执行一轮，直到追平或达到单轮批数上限 |
| `yicore.data-retention.zone` | `Asia/Shanghai` | Cron 解释时区 |
| `yicore.data-retention.batch-size` | `500` | 每个短事务锁定、归档和清理的最大行数 |
| `yicore.data-retention.max-batches-per-dataset` | `20` | 单次运行中每类数据允许的最大批次数 |
| `yicore.data-retention.troubleshooting-hot-days` | `14` | 执行步骤的热层保留天数 |
| `yicore.data-retention.business-hot-days` | `30` | 异步任务的热层保留天数 |
| `yicore.data-retention.audit-hot-days` | `90` | 终态回调、执行摘要和系统操作审计的热层保留天数，最小 31 天 |

上述项分别映射为 `YICORE_DATA_RETENTION_ENABLED`、`YICORE_DATA_RETENTION_CRON`、`YICORE_DATA_RETENTION_ZONE`、`YICORE_DATA_RETENTION_BATCH_SIZE`、`YICORE_DATA_RETENTION_MAX_BATCHES`、`YICORE_DATA_RETENTION_TROUBLESHOOTING_HOT_DAYS`、`YICORE_DATA_RETENTION_BUSINESS_HOT_DAYS` 和 `YICORE_DATA_RETENTION_AUDIT_HOT_DAYS`。

热层保留告警使用实际策略指标 `yicore_data_retention_hot_policy_seconds` 加两天余量，自动跟随自定义天数；关闭归档时该指标为 `NaN`，不再触发积压告警。部署时同时更新应用与 `docs/alerts/yicore-alerts.yml`，并按[保留运行手册](data-retention-runbook.md#指标与告警)核验策略值与规则。

执行指标的四个 GET 接口 `/api/engine/metrics/{overview,trend,chain-top,node-top}` 要求 `startTime` 和 `endTime` 使用含 `Z` 或明确偏移的 ISO 8601 时间；不接受无时区时间。查询区间为左闭右开，最长 31 天，起点不得早于当前时间减去 `audit-hot-days`，超出范围会返回参数错误。趋势按 UTC 小时或自然日分桶，响应的 `bucketStart` 标注 `UTC`。
指标页的“近 1 小时 / 24 小时 / 7 天 / 30 天”按实际经过的固定小时数计算，不按夏令时变化的本地日历时长计算；自定义时间按浏览器本地时间解释。

执行轨迹的列表和汇总 GET 接口 `/api/engine/trace/{list,summary}` 的 `startTimeFrom`、`startTimeTo` 同样要求含 `Z` 或明确偏移的 ISO 8601 时间。时间范围两端均包含；没有精确 `traceId` 时，缺少结束时间默认当前时间，缺少开始时间默认结束时间前 1 小时，跨度最长 31 天。精确 `traceId` 查询可不提供时间范围。页面的“今天”以浏览器本地自然日为起点，再转换为绝对时间发送。

## 调度

`yicore.job.provider` 支持 `none`、`local` 和 `xxl`，仓库默认 `none`。XXL 执行器、Admin 地址、凭证、Job Group、超时和控制台路径位于 `yicore.job.xxl.*`，详见 [调度 SPI](spi-job-scheduler.md)。

## Docker 环境变量

`.env.example` 提供 Compose 使用的变量（下列为主要项，完整清单以 `.env.example` 为准；其中五个密钥变量留空时 Compose 会拒绝启动）：

- `YICORE_DB_URL`、`YICORE_DB_USER`、`YICORE_DB_PASSWORD`、`YICORE_DB_ROOT_PASSWORD`、`YICORE_MYSQL_PORT`
- `YICORE_REDIS_ENABLED`、`YICORE_REDIS_ADDRESS`、`YICORE_REDIS_PASSWORD`、`YICORE_REDIS_HOST_PORT`
- `YICORE_JWT_SECRET`、`YICORE_BOOTSTRAP_TOKEN`、`YICORE_ALLOW_RESET_ADMIN`、`YICORE_ALLOW_LOGIN_PROTECTION_UNLOCK`
- `YICORE_INTERACTION_MASTER_KEY`、`YICORE_DATASOURCE_MASTER_KEY`、`YICORE_WEBHOOK_MAX_REQUEST_BYTES`、`YICORE_ENGINE_MAX_BODY_BYTES`
- `YICORE_DEPLOYMENT_MODE`（`development` 或 `production`）、`YICORE_TRUSTED_PROXIES`、`YICORE_CORS_ALLOWED_ORIGINS`、`YICORE_COOKIE_SECURE`、`YICORE_RUNTIME_ENABLED`、`YICORE_SWAGGER_ENABLED`
- `YICORE_AUTH_MAX_BODY_BYTES`（默认 `16384`，限制 `/api/auth/*` 请求体）
- `OTEL_EXPORTER_OTLP_ENDPOINT`、`OTEL_EXPORTER_OTLP_PROTOCOL` 等 `OTEL_*` 变量（均为可选：Compose 不内置 Collector，`OTEL_EXPORTER_OTLP_HEADERS` 仅在自带 Collector 需要认证头时设置）
- `YICORE_CALLBACK_WORKER_THREADS`、`YICORE_CALLBACK_MAX_IN_FLIGHT`
- `YICORE_EXECUTION_MAX_ATTEMPTS`、`YICORE_EXECUTION_BACKOFF_MS`
- `YICORE_EXECUTION_LEASE_DURATION_MS`、`YICORE_EXECUTION_HEARTBEAT_DELAY_MS`
- `YICORE_EXECUTION_POLL_DELAY_MS`、`YICORE_EXECUTION_RECOVERY_DELAY_MS`、`YICORE_EXECUTION_SHUTDOWN_GRACE_MS`
- `YICORE_DATA_RETENTION_ENABLED`、`YICORE_DATA_RETENTION_CRON`、`YICORE_DATA_RETENTION_ZONE`
- `YICORE_DATA_RETENTION_BATCH_SIZE`、`YICORE_DATA_RETENTION_MAX_BATCHES`
- `YICORE_DATA_RETENTION_TROUBLESHOOTING_HOT_DAYS`、`YICORE_DATA_RETENTION_BUSINESS_HOT_DAYS`、`YICORE_DATA_RETENTION_AUDIT_HOT_DAYS`
- `YICORE_JOB_PROVIDER`
- `YICORE_SERVER_PORT`、`YICORE_UI_PORT`

生产部署必须设置 `YICORE_DEPLOYMENT_MODE=production` 和 `YICORE_COOKIE_SECURE=true`；生产模式下 Cookie Secure 未启用会在启动期被拒绝。本地 HTTP 开发保持 `development` 与 `false`。

认证接口在 JSON 解析前限制请求体，超过上限返回 413；初始化与登录的用户名最长 64 字符，密码最长 72 个 UTF-8 字节（与 BCrypt 一致），设备和会话标识最长 128 字符。字段无效返回 400，不进入认证服务。

不要提交包含真实凭证的 `.env`。生产建议见 [security.md](security.md)。
