# 贡献指南

**简体中文** · [English](CONTRIBUTING_EN.md)

感谢参与奕枢（YiCore）开发。提交代码前请同时遵守 [行为准则](CODE_OF_CONDUCT.md) 和 [安全策略](SECURITY.md)。

## 开发环境

- JDK 21
- Maven 3.8+
- Node.js 20.19+ 与 npm 10+
- MySQL 8；涉及共享登录保护或集群对账时还需要 Redis 7
- 运行端到端测试时需要本机 Chrome

从仓库根目录验证工具版本：

```bash
java -version
mvn -version
node --version
npm --version
```

## 构建与测试

GitHub Actions 仅在推送 `v*` 版本标签时运行 CI 与发布。普通分支推送、Pull Request 和手动操作不触发工作流，定时 Dependabot 版本更新已停用；贡献前请在本地执行与改动相关的检查。

后端默认测试（完整发布验证见下方真实后端矩阵）：

```bash
mvn clean test
```

只验证相关 Java 模块时使用 Reactor 的 `-pl` 和 `-am`，例如：

```bash
mvn -pl yicore-engine -am test
```

前端完整验证：

```bash
cd yicore-ui
npm ci
npm run test:unit -- --run
npm run lint
npm run build
npm run test:e2e
```

动作示例独立于根 Reactor：

```bash
mvn -pl yicore-api -am install -DskipTests
mvn -f examples/demo-action/pom.xml test
```

## 真实后端集成测试

前端真实后端用例使用 `cd yicore-ui` 后运行 `npx playwright test --config playwright.real.config.ts`。`YICORE_E2E_BACKEND_URL` 可指定独立测试服务地址（默认 `http://127.0.0.1:8714`）；测试要求空的专用数据库、与服务一致的 `YICORE_BOOTSTRAP_TOKEN`，以及已注册的 `demo_sms` 测试网关。不要指向已有业务环境。

`mvn clean test` 默认跳过受系统属性控制的 MySQL、Redis 集成测试，以及百万行指标容量用例。跳过不等于验证通过；提交与发布记录须说明是否启用了门禁，并检查 Surefire 报告中的 skipped 数。发布需要完整真实后端矩阵，命令与 [CI](.github/workflows/ci.yml)、[发布工作流](.github/workflows/release.yml)一致。

| 门禁 | 覆盖与前提 |
| --- | --- |
| `-Dyicore.mysql.it=true` | 本地 mysqld 测试与外部 MySQL 测试共同受控；两种后端都需要准备 |
| `-Dyicore.mysql.tools=<目录>` | `mysql` / `mysqldump` 所在目录，用于当前 Schema 的备份与恢复演练；完整集成门禁必须提供 |
| `-Dyicore.flow.capacity=true` | 可视化流程容量样例，输出 p50/p95/p99、吞吐、堆及轨迹大小，详见 docs/visual-engine-capacity.md |
| `-Dyicore.redis.it=true` | 缓存、Webhook 幂等与登录失败窗口的真实 Redis 测试 |
| `-Dyicore.metrics.capacity=true` | 与 MySQL 门禁同时启用后运行 `millionRowHistogramCapacity`；写入百万行，预留磁盘与时间 |

下面命令从仓库根目录运行，采用单行写法，可用于 Bash 或 PowerShell。用专用测试服务与账号，不要连接生产数据库；外部 MySQL 测试需要创建/删除独立测试数据库的权限。`YOUR_*` 均为占位符。

### 本地 mysqld

这些引擎测试自行创建临时数据目录并启动 MySQL 8 进程：脚本首版本写入、外键、指标、归档、分区维护、发布装载、SQL 数据源。显式提供可执行文件路径，避免 Windows `PATH` 或个别用例的本机默认路径差异；部分用例缺少 mysqld 会跳过，另一些会直接失败。

```bash
mvn -pl yicore-engine -am test -Dyicore.mysql.it=true "-Dyicore.test.mysqld=C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe" "-Dtest=ScriptVersionMySqlIntegrationTest,EngineSchemaForeignKeyIntegrationTest,YcMetricsMapperMySqlIntegrationTest,DataArchiveMySqlIntegrationTest,PublishedArtifactLoaderMySqlIntegrationTest,SqlDataSourceMySqlIntegrationTest,ArchivePartitionMaintenanceMySqlIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false
```

Linux 可将路径换成 `/usr/sbin/mysqld`。该命令只选择本地 mysqld 测试，不要求外部 33307 端口 MySQL。

### 外部 MySQL

`DbYcIdempotencyStoreMySqlIntegrationTest`、`AsyncExecutionJobMySqlIntegrationTest`、`ClaimLeaseMySqlIntegrationTest` 和服务器的 Flyway/上下文装配测试连接外部 MySQL 8，读取 `yicore.mysql.url`、`yicore.mysql.user`、`yicore.mysql.password`。URL 为服务根地址（末尾 `/`），不指向已有业务数据库。

先构建真实 Worker jar，避免 `ServerContextAssemblyMySqlIntegrationTest` 因 Worker 缺失跳过，再独立运行这组测试：

```bash
mvn -pl yicore-script-worker -am package -DskipTests
mvn -pl yicore-engine,yicore-server -am test -Dyicore.mysql.it=true -Dyicore.mysql.url=jdbc:mysql://127.0.0.1:33307/ -Dyicore.mysql.user=YOUR_MYSQL_TEST_USER -Dyicore.mysql.password=YOUR_MYSQL_TEST_PASSWORD "-Dtest=DbYcIdempotencyStoreMySqlIntegrationTest,AsyncExecutionJobMySqlIntegrationTest,ClaimLeaseMySqlIntegrationTest,FlywayMySqlMigrationIntegrationTest,ServerContextAssemblyMySqlIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false
```

恢复演练运行服务器模块的 `VisualDatabaseRecoveryMySqlIntegrationTest`，需要相同的隔离外部 MySQL 和 `-Dyicore.mysql.tools=<mysql/mysqldump 所在目录>`。它验证当前 Schema 的备份恢复。

### 外部 Redis

使用专用 Redis 7 测试实例，支持测试使用的逻辑数据库（包括 14）。完整 Redis 组当前要求无密码的隔离测试实例：缓存与登录测试支持 `yicore.redis.password`，幂等测试目前只读取 `yicore.redis.address`，不读取密码；不要把该测试配置用于生产。

```bash
mvn -pl yicore-engine,yicore-server -am test -Dyicore.redis.it=true -Dyicore.redis.address=redis://127.0.0.1:6379 "-Dtest=RedissonCacheOpsRedisIntegrationTest,RedissonYcIdempotencyStoreRedisIntegrationTest,RedisLoginFailureStoreRedisIntegrationTest" -Dsurefire.failIfNoSpecifiedTests=false
```

### 指标容量与完整矩阵

只验证百万行指标用例：

```bash
mvn -pl yicore-engine -am test -Dyicore.mysql.it=true -Dyicore.metrics.capacity=true "-Dyicore.test.mysqld=C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe" "-Dtest=YcMetricsMapperMySqlIntegrationTest#millionRowHistogramCapacity" -Dsurefire.failIfNoSpecifiedTests=false
```

准备好本地 mysqld、外部 MySQL 与 Redis 后，使用 `verify` 保证 Reactor 中 Worker 先完成打包并运行 Failsafe 校验：

```bash
mvn clean verify -Dyicore.mysql.it=true -Dyicore.redis.it=true -Dyicore.metrics.capacity=true "-Dyicore.mysql.tools=C:\Program Files\MySQL\MySQL Server 8.0\bin" "-Dyicore.test.mysqld=C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe" -Dyicore.mysql.url=jdbc:mysql://127.0.0.1:33307/ -Dyicore.mysql.user=YOUR_MYSQL_TEST_USER -Dyicore.mysql.password=YOUR_MYSQL_TEST_PASSWORD -Dyicore.redis.address=redis://127.0.0.1:6379
```

发布内容检查从根目录运行 `node scripts/verify-no-local-secrets.mjs`。它检查 `.env` 与候选发布文件中的凭证赋值、已知令牌前缀、私钥 PEM/容器和带凭证 URI；只是启发式扫描，不扫描 Git 历史，也不能保证发现所有秘密。保留本地数据和私钥，确保它们未进入发布内容与 Docker 构建上下文；无需为发布删除本地资源。

## 代码与命名

- Java 使用 `com.yicore.*` 包名，平台对象使用 `Yc` 前缀，数据库对象使用 `yc_` 前缀。
- Runtime、Registry、Script Host、Worker 与通用 SPI 使用明确的领域名称。
- LogicFlow 的正式包名、类型、局部变量和 `lf-*` 样式标识保持库约定。
- 配置放在 `yicore.*` 命名空间；不要提交密码、令牌、私钥或生产 `.env`。
- 修改行为时增加或更新对应测试；不要降低断言强度来掩盖实现问题。
- 修改公共行为、配置、SPI 或命令时同步更新对应的中英文文档。

详细的仓库约束见 [项目标准](docs/project-standards.md)。

## Pull Request

Pull Request 应包含：

1. 问题背景和期望行为。
2. 实现范围以及明确未改变的契约。
3. 实际执行的验证命令与结果。
4. 数据库、API、配置或依赖的契约影响说明。
5. UI 变更的截图或录屏，以及桌面和移动视口验证。
6. 安全、隐私和资源消耗影响。

请保持提交聚焦，不混入无关格式化或重构。安全漏洞不要放入公开 Issue 或 Pull Request，按 [SECURITY.md](SECURITY.md) 私密报告。

## 许可证

提交的代码和文档按仓库 [MIT License](LICENSE) 授权。
