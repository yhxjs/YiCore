# YiCore 架构

**简体中文** · [English](architecture_EN.md)

YiCore 是规则和组件编排平台。系统围绕严格 IR、不可变版本、权威 Registry 和确定性 Runtime 建立边界，不包含人工审批或人工任务模型。

服务端运行于 Java 21、Spring Boot 4 / Spring Framework 7 和 Jetty。HTTP API 使用 Jackson 3，标识符以字符串输出，敏感字段不参与序列化。Engine 的文档和存储编码使用独立的 Jackson 2 ObjectMapper，与 HTTP 消息转换分离。

## 模块边界

```text
yicore-api             网关 HTTP RPC 协议、签名与动作注解契约
yicore-gateway-client  独立业务应用的动作发布、主动注册与心跳
yicore-common          Web、安全上下文、缓存和 Job SPI
yicore-runtime         IR 校验、编译、执行、上下文和轨迹协议
yicore-script-api      Script Host 与 Worker 的启动和通信契约
yicore-script-host     Worker 进程池、超时、回收和隔离边界
yicore-script-worker   Groovy 与 JavaScript 执行进程
yicore-engine          创作、版本、发布、Registry、执行和运营 API
yicore-server          Spring Boot 装配入口
yicore-job-xxl         可选 XXL-JOB 适配器
yicore-action-archetype 业务网关动作 Maven Archetype
yicore-ui              业务画布、组件/数据目录、系统管理
```

主依赖方向为 `server -> engine -> runtime`。`engine` 通过 `script-host` 调用 Worker，Worker 只依赖 `script-api`，不反向加载 Engine、Runtime、Server 或 Spring 应用类。

## 创作与发布

业务画布保存版本化编排文档，可以保存未完成的图；服务端校验后编译为 IR 并生成不可变执行版本。业务文档是唯一创作来源，IR 仅为编译产物。保存草稿不改变已发布执行快照。发布流程执行以下操作：

1. 解码并校验严格 IR、变量契约、limits 和节点关系。
2. 固定组件、脚本与数据操作的精确版本，构建完整引用闭包与能力指纹；指纹覆盖执行制品、运行 classpath/Java 版本以及脚本 Worker。构建升级后须重启、重新校验并按依赖顺序发布，详见[发布治理](visual-engine-governance.md)。
3. 校验字段类型、控制结构、权限、预算和依赖，运行已有回归样例并记录编译哈希。
4. 更新主记录的已发布版本指针和治理 revision，生成不可变发布包并部署到开发环境。
5. 事务提交后刷新进程内 Registry 快照，并发布集群对账信号。

测试和生产环境按开发→测试→生产逐级晋级同一发布包；重新发布不会直接改变测试或生产部署。调试入口使用开发环境，使用方与调度任务按配置的环境执行。晋级和环境回滚校验发布包、目标修订号及连接映射，详见[逻辑环境与晋级](visual-engine-governance.md#逻辑环境与晋级)。

MySQL 是发布状态的权威来源。Redis 可承载缓存、共享登录保护预算、同步 Webhook 幂等状态和 Registry 对账唤醒；节点收到对账信号后按资源、编码和 revision 过滤乱序消息，再从数据库重建快照。

## 执行与轨迹

调试、业务 HTTP、Webhook、异步回调、本地 cron 和 XXL-JOB 最终进入同一个发布链执行门面。Runtime 只接受已编译的严格 IR，并在执行预算内处理超时、循环次数、并行度、递归深度、节点执行次数和上下文大小。

每次执行固定链版本与编译哈希，生成 `traceId`，并按序号记录链、节点、尝试、分支、循环、脚本进程和上下文补丁事件。轨迹状态使用 `COMPLETE`、`INCOMPLETE` 或 `UNKNOWN`，不会根据缺失事件推断成功结果。

IR 1.1 的业务组件调用通过公开 Schema 校验输入输出，使用独立上下文，内部结束只返回当前组件。连接与数据操作分离，操作固定版本，连接凭证加密且每次执行使用 revision 快照。业务视图只展示授权的组件边界，内部步骤和指标聚合另查实现权限。

Webhook 绑定使用方流程授权，调度绑定执行用户，异步任务固定受理版本并在执行前重新检查。身份与资源检查位于 Engine/Server，Runtime 不依赖数据库、Web 或权限存储。

## 脚本边界

默认 `PROCESS` 模式为 Groovy 和 JavaScript 分别维护 Worker 池。Host 负责受控命令行、最小环境变量、专用临时目录、最大堆、启动超时、执行超时、空闲回收、最大执行次数和最大生命周期。

`CONTAINER` 是扩展模式，需要应用提供 `WorkerLauncher` 实现。容器配置契约要求禁用网络、只读根文件系统、移除 capabilities、启用 no-new-privileges，并设置内存、CPU、PID 与 tmpfs 上限。

## 数据模型

Flyway 使用唯一的 `V1__current_schema.sql` 初始化空数据库。完整领域设计见[规则引擎设计](visual-rule-engine-design.md)。主要职责如下：

| 分组 | 表 | 作用 |
| --- | --- | --- |
| 身份与配置 | `yc_user` / `yc_role` / `yc_permission` / `yc_menu` / `yc_resource_grant` / 关联表 / `yc_audit_log` / `yc_sys_config` | 多角色、菜单、资源授权和审计 |
| 业务创作 | `yc_chain_draft` / `yc_flow_version` / `yc_flow_test_case` | 未完成草稿、业务文档与 IR 对应、加密回归样例 |
| 组件与数据操作 | `yc_component` / `yc_component_version` / `yc_connection` / `yc_data_operation` / `yc_data_operation_version` | 公开契约、私有实现、连接凭证和不可变操作 |
| 链与脚本 | `yc_chain` / `yc_chain_version` / `yc_script` / `yc_script_version` | 草稿/发布指针与不可变版本 |
| 执行与轨迹 | `yc_exec_log` / `yc_exec_step` | 执行快照与有序事件 |
| 交互 | `yc_interaction_consumer` / `yc_interaction_own_key` / `yc_interaction_nonce` | 加密交互的消费方、平台密钥与防重放记录 |
| 异步任务与回调 | `yc_execution_job` / `yc_callback_delivery` | 异步执行任务与回调投递状态 |
| 归档 | `yc_exec_log_archive` / `yc_exec_step_archive` / `yc_execution_job_archive` / `yc_callback_delivery_archive` | 终态执行、事件、任务与回调的分区归档 |
| 引用索引 | `yc_ref_index` | 脚本、组件和数据操作的固定版本引用 |
| 调度 | `yc_job_trigger` | 定时触发配置 |
| 执行授权 | `yc_consumer_flow_grant` | 使用方可执行流程 |
| 环境与部署 | `yc_environment` / `yc_environment_connection` / `yc_flow_release_package` / `yc_flow_deployment` / `yc_flow_deployment_history` | 逻辑环境、连接绑定、发布包和部署历史 |

链和脚本各有两个复合外键，确保草稿与发布指针只能引用同一资源的精确版本。

IR 内的变量、节点、limits 和 UI 元数据随版本保存，不拆分为独立变量或模板持久化模型。

## 接口边界

- 身份接口：`/api/auth/**`
- 用户、角色、菜单和资源授权：`/api/system/**`
- 业务流程、组件、连接、操作：`/api/engine/flows`、`business-components`、`connections`、`data-operations`
- 运营和执行接口：`/api/engine/**`
- 异步执行任务管理：`/api/execution-jobs/**`（管理员 JWT）
- 回调交付管理：`/api/callback-deliveries/**`（管理员 JWT）
- Webhook：`/api/webhook/**`
- OpenAPI：`/v3/api-docs` 与 `/swagger-ui/**`

调用契约见 [HTTP API](api.md)，配置见 [configuration.md](configuration.md)，IR 语义见 [ir-model.md](ir-model.md)，安全边界见 [security.md](security.md)。
