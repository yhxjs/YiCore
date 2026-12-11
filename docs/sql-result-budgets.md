# SQL 数据源读取预算

MySQL 数据操作通过 `MySqlDataConnector` 调用 `SqlDataSourceHandler`，在读取每个字段、每一行时检查预算，超限后拒绝整个结果，不返回截断数据。Handler 返回完整行列表；数据操作层的 `single: true` 只接受零行或一行，返回 null 或完整行对象，多行报错。

结果列标签必须在不区分大小写时唯一，包括空结果集的元数据。联表查询应使用明确的 `AS` 别名，例如 `a.id AS source_id, b.id AS target_id`；同名列或 `id` / `ID` 冲突会拒绝整个结果，不合并字段。

```json
{
  "sql": "select name, description from catalog where id=${id}",
  "single": false,
  "maxRows": 100,
  "maxColumnBytes": 65536,
  "maxResultBytes": 1048576
}
```

| 操作定义配置 | 默认值及硬上限 | 计量方式 |
| --- | --- | --- |
| `maxRows` | 1000 | 返回行数；额外读取一行用于发现超限 |
| `maxColumnBytes` | 1048576（1 MiB） | 文本的 UTF-8 字节数、二进制的原始字节数、数值/日期等规范化文本的字节数 |
| `maxResultBytes` | 2097152（2 MiB） | 服务转换后的 Plain JSON 的 UTF-8 大小，包括列名、分隔符、括号、引号与转义 |

三个配置仅接受正整数，允许减小预算，不能超过硬上限。底层 `SqlDataSourceHandler` 本身的总结果默认值及硬上限为 8 MiB，但数据操作的配置校验、预览与执行都使用更严格的 2 MiB 上限。

二进制以 `byte[]` 返回，服务将其转换成有符号字节的 JSON 数组，因此结果预算包含数组展开大小，例如 `[-128,127]` 计 10 字节。时间类型按 JDBC 类型返回，结果记账使用 ISO 时间字符串转换。

TEXT/CLOB/字符列通过 `Reader` 读取，BLOB/二进制列通过 `InputStream` 读取。每次读取最多为剩余预算加一个单位，逐字符或逐字节记账后再保留值；超限时及时停止并关闭流。后续列和行不再进入应用结果集合。数值、布尔和日期等有界 JDBC 类型按 JDBC 类型转换；不支持的 JDBC 类型直接拒绝，避免对未知大对象调用 `getObject`。

超限统一为不可重试的 `EXECUTION` 组件失败，原因信息稳定为 `SQL data source column byte limit exceeded`、`SQL data source result byte limit exceeded` 或 `SQL data source row limit exceeded`。配置无效为不可重试的 `CONFIGURATION` 失败；暂时性数据库故障可重试，查询超时按语句设置。

业务查询使用独立 MySQL 连接。Handler 在默认 forward-only/read-only 预编译语句上设置 `fetchSize=Integer.MIN_VALUE`，明确启用 Connector/J 的逐行 streaming；普通正数 fetch size 并不能单独防止驱动缓存整个结果集。该设置不更改共享 `JdbcTemplate` 配置。

这些预算约束应用持有的结果和 LOB 物化，不代表 JVM 堆内存的精确上限。Connector/J 的协议实现仍可能缓存当前单行的网络包，获取字符流时也可能先解码当前字段；预算无法消除这层驱动内存。查询应仅选择所需列，避免无界的大字段；数据库 `max_allowed_packet` 是这层数据包大小的部署边界。Streaming 结果关闭时驱动还可能消费剩余网络数据，应用不会将其加入结果集合。
