<div align="center">

<img src="yicore-ui/public/yicore-mark.png" alt="YiCore" width="76" />

# YiCore / 奕枢

**简体中文** · [English](README_EN.md)

**面向开发与业务团队的可视化规则与组件编排平台**

[![License: MIT](https://img.shields.io/badge/license-MIT-green.svg)](LICENSE)
[![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Vue 3](https://img.shields.io/badge/Vue-3-42b883?logo=vuedotjs&logoColor=white)](https://vuejs.org/)

[快速开始](#快速开始) · [核心能力](#核心能力) · [架构](#架构) · [文档](#文档) · [参与项目](#参与项目)

<a href="artifacts/yicore-15s-promo.mp4"><img src="artifacts/yicore-promo-poster.png" alt="奕枢 YiCore 15 秒品牌宣传片" width="800" /></a>

[观看 15 秒宣传片](artifacts/yicore-15s-promo.mp4)

</div>

## 核心能力

YiCore 面向实时业务请求和小批量处理，通过可视化画布配置数据获取、清洗、字段映射与条件流转。开发者可把流程片段发布为只公开输入输出的组件，业务人员按授权复用。业务文档经服务端校验生成执行 IR，发布版本独立于草稿。后端使用 Spring Boot 4 / Spring Framework 7，前端使用 Vue 3 / LogicFlow。

| 能力 | 说明 |
| --- | --- |
| 用户与权限 | 用户、多角色、菜单与操作权限、资源授权、即时撤权及审计 |
| 可视化创作 | 字段表单、映射、清洗、组件内列表与循环、分支和样例试跑 |
| 多源数据 | HTTP、独立 MySQL、静态 JSON；连接凭证与版本化数据操作分离 |
| 业务组件 | 片段提取、公开输入输出、私有实现、固定版本复用与升级影响 |
| 不可变发布 | 校验、回归样例门禁、精确依赖版本、开发→测试→生产晋级与环境回滚 |
| 统一执行 | 调试、业务 API、Webhook、回调和调度共用执行门面与预算 |
| 脚本 Worker | Groovy / JavaScript 在独立进程中运行，约束堆、环境、目录与生命周期 |
| 轨迹与扩展 | 有序事件、`traceId`、完整性状态，以及独立业务网关 HTTP RPC 和 Job SPI |

项目聚焦规则与组件编排，不包含人工审批、人工任务收件箱、组织架构或长期挂起的 BPM 流程。

## 快速开始

本地源码运行需要 **JDK 21、Node.js 20.19+、npm 10+ 和 MySQL 8**。使用仓库内的 Maven Wrapper；构建和 Server 使用 JDK 21，JavaScript 的独立 Worker 还需要 **GraalVM Community 25.6.5.1 (JDK 25.0.5.1)**，或提供与 GraalJS 25.6.5.1 兼容 JVMCI 编译器的运行时。

本次完整安装、构建和测试使用 **Node.js 24**。使用 Docker Compose 的配置步骤见[快速开始手册](docs/quickstart.md#docker-compose)，镜像已包含 Worker 运行时。

### 1. 数据库与环境变量

创建空数据库，表结构由 Server 首次启动时的 Flyway 迁移创建：

```bash
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS yicore DEFAULT CHARSET utf8mb4 COLLATE utf8mb4_unicode_ci;"
```

在启动后端的 shell / IDE 中设置以下环境变量。直接启动 JVM **不会自动读取** Compose 使用的 `.env`。

| 变量 | 本地配置 |
| --- | --- |
| `YICORE_DB_URL` | `jdbc:mysql://localhost:3306/yicore?useUnicode=true&characterEncoding=utf8&serverTimezone=GMT%2B8` |
| `YICORE_DB_USER` | 有权访问该库的本地账号，默认 `yicore` |
| `YICORE_DB_PASSWORD` | 该账号的实际密码 |
| `YICORE_JWT_SECRET` | 独立运行 `openssl rand -hex 32` 生成 |
| `YICORE_BOOTSTRAP_TOKEN` | 再独立运行 `openssl rand -hex 32` 生成 |

异步执行载荷、加密回调和交互私钥使用 `YICORE_INTERACTION_MASTER_KEY`；数据源连接配置使用 `YICORE_DATASOURCE_MASTER_KEY`。各密钥独立生成，使用 `openssl rand -base64 32` 后解码必须为 32 字节。留空可启动，但依赖该密钥的操作会拒绝执行；写入密文后不得随意更换，需离线备份。不要将真实凭证放进命令行参数或仓库。

### 2. 构建并启动后端

从仓库根目录运行，把占位符替换为 GraalVM `java` / `java.exe` 的绝对路径：

```bash
./mvnw -pl yicore-server,yicore-script-worker -am package -DskipTests
java -jar yicore-server/target/yicore-server-1.0.0.jar "--yicore.runtime.worker-java-executable=YOUR_GRAALVM_JAVA_EXECUTABLE"
```

PowerShell 使用 `.\mvnw.cmd` 替代 `./mvnw`。默认 Worker JAR 位于 `yicore-script-worker/target/yicore-script-worker.jar`；单实例默认关闭 Redis 和集群同步，调度 provider 为 `none`。

### 3. 启动运营台

在另一个终端运行：

```bash
cd yicore-ui
npm ci
npm run dev
```

访问 <http://localhost:8521>，填写 `YICORE_BOOTSTRAP_TOKEN` 创建管理员并登录。API 位于 <http://localhost:8714>，开发服务器已代理 `/api`。

1. 管理员配置用户、角色和资源权限；开发者准备数据操作与可复用组件。
2. 在“业务流程”配置输入输出、步骤和连接，保存草稿、试跑并完成校验。
3. 发布版本后，通过“去试跑”调试开发环境版本，在轨迹中查看执行结果。
4. 需要在测试或生产环境使用时，在“环境晋级”中按开发→测试→生产逐级晋级；用到数据连接时先配置目标环境的连接映射。

功能使用说明：[用户与权限](docs/user-access-management.md)、[业务流程画布](docs/business-flow-authoring.md)、[业务组件](docs/business-components.md)、[数据连接与操作](docs/data-connections-and-operations.md)。首次部署使用空数据库；执行身份配置见[发布与执行身份](docs/visual-engine-governance.md)。

Docker Compose、完整配置和故障排查见[快速开始](docs/quickstart.md)。OpenAPI 默认关闭，本地按 [HTTP API 文档](docs/api.md)启用后访问 `/swagger-ui/index.html`。

## 架构

```mermaid
flowchart LR
    UI["Vue / LogicFlow"] --> Server["yicore-server<br/>HTTP 装配"]
    Server --> Engine["yicore-engine<br/>创作 / 发布 / Registry"]
    Engine --> Runtime["yicore-runtime<br/>编译 / 执行 / 轨迹"]
    Engine --> Host["yicore-script-host"]
    Host --> Worker["yicore-script-worker<br/>Groovy / JavaScript"]
    Engine --> DB[("MySQL 8<br/>权威状态")]
    Engine -.-> Redis[("Redis 7<br/>可选缓存、共享预算、幂等与对账")]
    Plugins["业务网关 HTTP RPC / Job SPI"] --> Engine
```

发布将精确版本和引用闭包固定为发布包，并更新开发环境部署；测试、生产环境通过晋级使用同一发布包。事务提交后 Registry 刷新执行快照，修改草稿不会改变已部署执行。MySQL 是部署状态的权威来源；Redis 可提供缓存、共享登录保护预算、同步 Webhook 幂等状态和 Registry 对账信号。模块职责、依赖方向与持久化边界见[架构文档](docs/architecture.md)，节点语义见 [IR 模型](docs/ir-model.md)。

## 开发与验证

```bash
# 仓库根目录：默认 Java 测试
./mvnw clean test

# 前端
cd yicore-ui
npm ci
npm run test:unit -- --run
npm run lint
npm run build
npm run test:e2e
```

`npm run lint` 执行 TypeScript 类型检查，构建还包含类型安全与包体预算检查。默认 Java 测试不启用 MySQL / Redis 集成和容量门禁。完整验证需准备独立 MySQL 8、Redis 7 与 Worker 运行时，再显式启用 `yicore.mysql.it`、`yicore.redis.it`、`yicore.metrics.capacity`、`yicore.flow.capacity`；浏览器测试需要 Chrome，真实后端冒烟还需要已运行的 Server。完整命令见[贡献指南](CONTRIBUTING.md)，自动化步骤见 [CI 配置](.github/workflows/ci.yml)。

## 安全与运维

- 管理端面向可信管理员，浏览器认证使用 HttpOnly Cookie；生产部署使用 HTTPS，并保持 Swagger 关闭。
- `PROCESS` Worker 提供进程隔离和资源约束，不是抵御任意恶意代码的操作系统沙箱；隔离边界和部署要求见[安全指南](docs/security.md)。
- 执行数据可能包含业务字段，应限制访问并避免不必要的个人信息；归档分区默认永久保留，配置正数保留期会删除超期分区，见[数据保留手册](docs/data-retention-runbook.md)。
- 指标与告警见[可观测性](docs/observability.md)，备份恢复见[数据保留手册](docs/data-retention-runbook.md#容量备份与恢复演练)。

## 文档

| 主题 | 中文 | English |
| --- | --- | --- |
| 快速开始 | [中文](docs/quickstart.md) | [English](docs/quickstart_EN.md) |
| HTTP API | [中文](docs/api.md) | [English](docs/api_EN.md) |
| 架构 | [中文](docs/architecture.md) | [English](docs/architecture_EN.md) |
| IR 模型 | [中文](docs/ir-model.md) | [English](docs/ir-model_EN.md) |
| 配置 | [中文](docs/configuration.md) | [English](docs/configuration_EN.md) |
| 安全 | [中文](docs/security.md) | [English](docs/security_EN.md) |
| 可观测性 | [中文](docs/observability.md) | [English](docs/observability_EN.md) |
| 数据保留与归档 | [中文](docs/data-retention-runbook.md) | [English](docs/data-retention-runbook_EN.md) |
| 部署验签与回滚 | [中文](docs/deployment-verification-and-rollback.md) | [English](docs/deployment-verification-and-rollback_EN.md) |
| 业务网关接入 | [中文](docs/spi-action-plugin.md) | [English](docs/spi-action-plugin_EN.md) |
| 调度 SPI | [中文](docs/spi-job-scheduler.md) | [English](docs/spi-job-scheduler_EN.md) |
| 工程与开源标准 | [中文](docs/project-standards.md) | [English](docs/project-standards_EN.md) |
| 示例 | [中文](examples/README.md) | [English](examples/README_EN.md) |

## 参与项目

贡献前请阅读[贡献指南](CONTRIBUTING.md)和[行为准则](CODE_OF_CONDUCT.md)。使用与部署问题见[支持说明](SUPPORT.md)，版本变化见[更新日志](CHANGELOG.md)。

官方仓库为 [yhxjs/YiCore](https://github.com/yhxjs/YiCore)，使用问题和功能建议可通过 [Issues](https://github.com/yhxjs/YiCore/issues) 反馈。私密漏洞报告渠道尚未启用；安全问题请遵循[安全策略](SECURITY.md)，仅通过维护者确认的私密渠道报告，勿公开披露漏洞细节。

## 许可证

YiCore 使用 [MIT License](LICENSE)。
