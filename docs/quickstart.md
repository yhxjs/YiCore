# YiCore 快速开始

**简体中文** · [English](quickstart_EN.md)

## 环境

- JDK 21 与 Maven 3.8+
- 本地 `PROCESS` 脚本 Worker 使用 GraalVM Community 25.6.5.1 (JDK 25.0.5.1)，或提供与 GraalJS 25.6.5.1 兼容 JVMCI 编译器的等价运行时；Compose 镜像已提供
- Node.js 20.19+ 与 npm 10+
- Docker Compose，或本地 MySQL 8
- 本地端到端测试需要 Chrome

先确认构建使用的 `java -version` 和 `mvn -version` 都指向 JDK 21。Worker JVM 可独立配置，不能把构建 JDK 21 的要求当作 JavaScript Worker 的运行条件。

## Docker Compose

```bash
test -f .env || cp .env.example .env
```

编辑 `.env`，分别用 `openssl rand -hex 32` 生成 `YICORE_DB_ROOT_PASSWORD`、`YICORE_DB_PASSWORD`、`YICORE_REDIS_PASSWORD`、`YICORE_JWT_SECRET` 和 `YICORE_BOOTSTRAP_TOKEN`；这五项为必填，留空时 `docker compose up` 会拒绝启动。

以上为 Bash 命令，只在 `.env` 不存在时复制模板，保留已有本地配置。PowerShell 可使用 `if (-not (Test-Path -LiteralPath .env)) { Copy-Item -LiteralPath .env.example -Destination .env }`。不要把真实凭证发布到仓库。

`YICORE_INTERACTION_MASTER_KEY` 和 `YICORE_DATASOURCE_MASTER_KEY` 各自使用独立的 `openssl rand -base64 32` 结果，满足 AES 主密钥解码后 32 字节的契约，然后启动：

```bash
mvn -pl yicore-server,yicore-script-worker -am package -DskipTests
docker compose up -d --build
docker compose ps
```

MySQL 只创建空的 `yicore` 数据库，Server 首次启动时由
`yicore-server/src/main/resources/db/migration/V1__current_schema.sql` 创建当前表结构、约束、索引、分区及权限种子。

首次部署使用空数据库与数据卷。

访问 <http://localhost:8521> 创建管理员，初始化页需填写部署配置中的 `YICORE_BOOTSTRAP_TOKEN`。API 位于 <http://localhost:8714>，OpenAPI UI 位于 <http://localhost:8714/swagger-ui/index.html>（默认关闭，需设置 `YICORE_SWAGGER_ENABLED=true`，仅建议本地开发）。

查看日志或停止环境：

```bash
docker compose logs -f yicore-server
docker compose down
```

`docker compose down` 保留 MySQL 和终态补写 journal 的 volume；需要新空库时请在确认数据可删除后单独移除 volume。不要在仍有待补写记录时删除 `finalization-data`。

## 本地运行

创建空数据库，Schema 会在 Server 首次启动时由 Flyway V1 创建：

```bash
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS yicore DEFAULT CHARSET utf8mb4 COLLATE utf8mb4_unicode_ci;"
```

直接运行 JVM 不会自动加载 Compose 的 `.env`。启动前在当前 shell/IDE 的环境中注入 `YICORE_DB_PASSWORD`、`YICORE_JWT_SECRET` 和 `YICORE_BOOTSTRAP_TOKEN`；JWT 与初始化凭证分别用独立的 `openssl rand -hex 32` 结果。异步执行载荷、加密回调或交互私钥需要 `YICORE_INTERACTION_MASTER_KEY`；保存数据源连接配置需要 `YICORE_DATASOURCE_MASTER_KEY`。各自用独立的 `openssl rand -base64 32` 生成，解码后为 32 字节；缺少密钥时应用仍可启动，但依赖它的操作会拒绝执行。数据库用户名默认 `yicore`，使用其他账号时设置 `YICORE_DB_USER`，数据库地址可用 `YICORE_DB_URL` 覆盖。不要把凭证放进进程参数或提交到仓库。

构建并启动后端（下面多行续行采用 Bash；PowerShell 可把 `java` 命令写成一行）：

将 `YOUR_GRAALVM_JAVA_EXECUTABLE` 替换为 GraalVM `java`/`java.exe` 的绝对路径，保留引号以支持含空格的路径。Server 仍由构建环境的 JDK 21 启动，`yicore.runtime.worker-java-executable` 为两种语言的 Worker 指定独立 JVM；详见[Worker 配置](configuration.md)。

```bash
mvn -pl yicore-server,yicore-script-worker -am package -DskipTests
java -jar yicore-server/target/yicore-server-0.1.0.jar \
  "--yicore.runtime.worker-java-executable=YOUR_GRAALVM_JAVA_EXECUTABLE" \
  --yicore.redis.enabled=false \
  --yicore.registry.cluster-sync.enabled=false \
  --yicore.job.provider=none
```

默认 Worker 路径是 `yicore-script-worker/target/yicore-script-worker.jar`，因此应从仓库根目录启动后端。也可以通过 `yicore.runtime.worker-jar` 使用绝对路径。

终态写入 MySQL 失败时，结果先落到 `yicore.execution.finalization-journal-dir`（本地默认为 `./data/finalization`），恢复后自动补写。容器使用持久的 `finalization-data` volume；其他部署必须为每个实例挂载可写且在重启后保留的私有目录，并对目录和备份限制访问。出现持续的终态补写重试告警时，请先恢复数据库，再检查该目录中的待处理记录，切勿直接清空。

启动前端：

```bash
cd yicore-ui
npm ci
npm run dev
```

开发服务默认位于 <http://localhost:8521>，API 代理配置位于 `yicore-ui/vite.config.ts`。

## Worker 容器隔离（可选）

默认 `yicore.runtime.worker-mode=PROCESS`：脚本 Worker 是独立 JVM 进程，自带堆上限（`yicore.runtime.worker-max-heap-mb`，默认 128）与环境变量白名单（`yicore.runtime.worker-environment-allowlist`）。生产环境可将 `yicore.runtime.worker-mode` 设为 `CONTAINER` 获得容器级隔离，默认限额为内存 256 MiB、CPU 1.0、PID 64、tmpfs 16 MiB（见 `RuntimePlatformProperties` 默认值，可通过 `yicore.runtime.container-*` 调整）。该模式要求宿主机具备容器运行时；仓库未内置容器启动器，还需自行提供 `WorkerLauncher` Bean，否则启动失败（`CONTAINER mode requires a WorkerLauncher implementation`）。

PROCESS 模式下脚本超时依赖宿主侧 kill，超时窗口期内脚本会占满单个 CPU 核；建议单机 Worker 数不超过 CPU 核数，或改用 container 模式获得 CPU 配额限制。

## 第一次执行

1. 初始化管理员并登录。
2. 在“业务流程”中新建流程，配置输入输出字段、步骤和连接。
3. 保存草稿并通过静态校验。
4. 发布精确版本；系统生成不可变发布包并部署到开发环境。
5. 通过“去试跑”进入调试页，执行开发环境的已部署版本。
6. 在轨迹页核对链版本、编译哈希、`traceId`、完整状态和事件顺序。
7. 需要在测试或生产环境执行时，在“业务流程”的“环境晋级”中按开发→测试→生产晋级同一发布包；用到数据连接时，先在“数据连接”配置目标环境的连接映射。

修改草稿不会影响已部署执行。重新发布只更新开发环境；测试和生产环境通过晋级或各自部署历史的回滚切换版本。使用方和调度任务按配置的逻辑环境执行，详见[发布治理](visual-engine-governance.md#逻辑环境与晋级)。

调试请求等待 630 秒，覆盖最大 600 秒执行预算及收尾，内置 nginx 的 Engine 代理等待 660 秒；外部代理也应覆盖该等待预算。
客户端在执行前生成可查询的 `traceId`，仅作为关联标识；网络或代理超时显示“结果未知”，原执行可能继续，请先查看轨迹再决定是否重新执行。

## 常见问题

| 现象 | 检查项 |
| --- | --- |
| 后端无法连接数据库 | JDBC URL、用户、密码、MySQL 8 时区与字符集 |
| 脚本 Worker 启动失败 | Worker 使用的 GraalVM/JVMCI 运行时、`yicore.runtime.worker-java-executable`、Worker jar 路径、临时目录权限 |
| 多实例发布状态不同步 | Redis 连接和 `yicore.registry.cluster-sync.enabled=true` |
| 前端 API 失败 | 后端 8714 端口、Vite/nginx 代理和 JWT 登录状态 |
| E2E 找不到浏览器 | 安装 Chrome，并确认 Playwright 可使用 `channel: chrome` |

配置详情见 [configuration.md](configuration.md)，业务流程接口与调用示例见 [HTTP API](api.md)，服务端执行 IR 规则见 [ir-model.md](ir-model.md)，安全要求见 [security.md](security.md)。使用 Release 镜像部署生产环境时，按[部署验签与回滚](deployment-verification-and-rollback.md)验证不可变摘要、签名与证明，并预先记录回滚摘要。
