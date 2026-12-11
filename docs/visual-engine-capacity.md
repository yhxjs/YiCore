# 可视化规则引擎容量验证

容量验证使用隔离测试环境和固定参考数据。执行预算是保护上限，生产容量需结合业务图、外部服务、连接池和持久化成本测量。

## 验证场景

| 维度 | 常规样例 | 上限样例 |
| --- | --- | --- |
| 业务节点 | 30 | 200 |
| 组件调用深度 | 3 | 8 |
| 批量记录 | 100 | 1,000 |
| 并发请求 | 10 | 50 |
| 输入输出 | 256 KiB | 2 MiB |

纯内存场景预先编译文档，测量 Runtime 执行及内存轨迹收集，同时断言输出正确。记录预热次数、样本数、p50/p95/p99、吞吐、堆占用和 GC；单独测试的上限不代表所有维度可同时达到。

端到端场景覆盖 HTTP、MySQL、组件调用、API 鉴权和轨迹持久化，并分别记录排队、连接等待、外部服务和引擎耗时。还需验证持续负载、超时、取消及超限失败，不能通过放大预算掩盖瓶颈。

## 运行方式

纯内存容量：

```text
./mvnw -B --no-transfer-progress -pl yicore-engine -am -Dtest=FlowCapacityTest -Dsurefire.failIfNoSpecifiedTests=false -Dyicore.flow.capacity=true test
```

真实订单及恢复演练：配置独立测试 MySQL，通过 `-Dyicore.mysql.it=true`、`-Dyicore.mysql.url=jdbc:mysql://127.0.0.1:<port>/` 和测试账号运行 `VisualEngineAcceptanceMySqlIntegrationTest` / `VisualDatabaseRecoveryMySqlIntegrationTest`；恢复演练另指定 `-Dyicore.mysql.tools=<mysql/mysqldump所在目录>`。测试自行生成并删除随机 schema。
