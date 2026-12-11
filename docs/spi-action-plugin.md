# 奕枢业务网关 HTTP RPC 接入

**简体中文** · [English](spi-action-plugin_EN.md)

管理接口 `GET /api/engine/gateway/providers?current=1&size=10` 返回分页对象 `list / total / current / size / pages`，默认每页 10 个注册方，最多 100 个。分页只包含当前租户的注册方，实例随当前页批量加载。运营台翻页、调整每页数量及展开后的刷新均使用同一分页范围。

注册方视图包含管理配置 `revision`，初始值为 1。`PUT /api/engine/gateway/providers/{id}` 必须提交打开表单时取得的 revision，保存成功后加 1；遗漏或无效值返回 400，陈旧版本返回 409。冲突时表单保留输入，关闭并重新打开、核对最新启停状态后再保存；不得自动取新 revision 覆盖别人的修改。注册、心跳、轮询和密钥旋转不改变管理配置 revision。

独立业务应用主动向 YiCore 注册网关。平台保存动作定义和实例租约，画布根据动作参数生成配置，执行时通过 HTTP 发送自定义 JSON RPC 请求。业务代码运行在业务应用中，不加载到 YiCore Server。

## 配置注册方

打开 **业务接入 → 网关注册方 → 新建注册方**，填写网关名称、唯一网关标识并启用接入。实例启动后使用该注册方的凭证主动注册，自行上报完整调用地址，例如 `http://10.0.0.12:9090/yicore/rpc`。地址必须能从 YiCore 服务端访问，支持内网地址；新增实例无需修改平台配置。

保存后复制一次性显示的 **Access Key / Secret**，配置到对应业务应用。Secret 为 32 个随机字节的无填充 Base64URL 字符串，以平台 `YICORE_INTERACTION_MASTER_KEY` 加密后保存，不在查询接口返回。注册方的租户由当前平台身份确定，业务应用不能提交或修改租户。

同一页展开网关，可以查看实例标识、来源 IP、调用地址、在线状态、最近心跳及动作参数。来源 IP 是接收连接的地址；有代理时实际调用目标以“调用地址”为准。页面展开时每 10 秒刷新。停用或重置密钥会立即使已有租约失效，实例需要重新注册；修改名称或说明不影响在线实例。

查看和管理分别使用已有的 `interaction:read`、`interaction:manage` 权限；动作目录使用 `component:read`。只有该租户已启用且注册过动作的网关出现在画布左侧。

每次流程、草稿或组件执行准入都会重新检查网关存在、启用且属于执行租户。跨租户迁移流程后，仍引用原租户网关的版本会被拒绝执行，需替换为目标租户网关并重新发布。

实例列表优先显示在线实例，最多展示最近 200 条；超过上限时页面明确提示数量仅代表已展示部分。选路直接查询全部在线实例，不受展示上限影响。离线超过 24 小时的记录每分钟分批清理，每批最多 1000 条；已续约的实例不会因旧过期时间被清理。过期实例需要重新注册才能恢复心跳。

## Java 接入端

```xml
<dependency>
  <groupId>com.yicore</groupId>
  <artifactId>yicore-gateway-client</artifactId>
  <version>0.1.0</version>
</dependency>
```

Java 21；接入端依赖 `yicore-api` 和 Jackson，不依赖 YiCore Engine 或 Spring。支持把自己的 Spring Bean 作为普通对象传给接入端。

```java
@ActionSubject(code = "order_gateway", name = "订单网关", type = "BIZ")
public class OrderActions {
    @ActionMethod(code = "lookup", name = "查询订单")
    public Map<String, Object> lookup(
            @ActionParam(name = "id", label = "订单号", required = true) String id) {
        return Map.of("id", id, "status", "CREATED");
    }
}

var gateway = new GatewayClient(new GatewayClient.Config(
    "https://yicore.example.com", "order_gateway", "order-1",
    "http://10.0.0.12:9090/yicore/rpc", "0.0.0.0", 9090,
    System.getenv("YICORE_GATEWAY_KEY"), System.getenv("YICORE_GATEWAY_SECRET")
, GatewayClient.Config.DEFAULT_NONCE_CAPACITY), new OrderActions());
gateway.start();
// 应用退出时调用 gateway.close()，或绑定应用的销毁生命周期。
```

`@ActionSubject.code` 必须与注册方配置一致。`@ActionMethod` 只能暴露公开方法，每个参数必须有 `@ActionParam`。参数类型为 `string / number / boolean / json`；未填写 `type` 时由注解默认使用 `string`，显式空字符串或空白类型无效，注册会被平台拒绝。平台解析默认值、必填和枚举约束，发送 JSON；应用端把 JSON 转换成方法参数。返回值必须可序列化为 JSON，`void` 返回空结果。接入端自带 HTTP 监听器，HTTPS 地址可指向业务应用前的 TLS 代理。

一个接入端对应一个网关实例，可以传入多个同网关的业务对象。不同实例应使用不同 `instanceId` 和地址，但相同网关凭证及动作定义。首次注册失败会每 30 秒重试；注册成功后每 30 秒心跳，90 秒未续约离线。正常关闭发送下线请求，异常退出由租约自动失效。平台重启不会丢失注册目录；实例还需持续续约。

## 跨语言 JSON 协议

所有管理请求发往 `POST /api/gateway/rpc`；平台调用业务应用时向注册的 `endpoint` 发送 POST。`endpoint` 由实例上报，须为不超过 1024 字符的完整 HTTP/HTTPS 地址，不能包含凭证、查询参数或片段，显式端口须在 1 至 65535 之间。相同实例标识重新注册时会更新地址。Content-Type 为 `application/json`，UTF-8 编码，单次请求和响应不超过 1 MiB。

```json
{
  "version": "yicore-gateway/2",
  "requestId": "2b9f6198-9059-4f63-8126-f19b21e498be",
  "method": "REGISTER",
  "gatewayCode": "order_gateway",
  "instanceId": "order-1",
  "payload": {
    "endpoint": "http://10.0.0.12:9090/yicore/rpc",
    "actions": [{
      "code": "lookup", "name": "查询订单", "desc": "",
      "voidReturn": false,
      "params": [{
        "name": "id", "label": "订单号", "type": "string",
        "required": true, "enumOptions": [], "defaultValue": "", "desc": ""
      }]
    }]
  }
}
```

| method | 方向 | payload |
| --- | --- | --- |
| REGISTER | 业务应用 → YiCore | endpoint、完整 actions 列表 |
| HEARTBEAT | 业务应用 → YiCore | `{}` |
| UNREGISTER | 业务应用 → YiCore | `{}`，可重复发送 |
| INVOKE | YiCore → 业务应用 | `{"actionCode":"lookup","actionContractHash":"d65b9892e80ffb61011c7b88afbd18e68ba170018e8ce7fba54e2607025e47c4","params":{"id":"A1"}}` |

所有请求的 `requestId` 等于签名头 `X-Yicore-Nonce`。响应为：

```json
{
  "version": "yicore-gateway/2",
  "requestId": "2b9f6198-9059-4f63-8126-f19b21e498be",
  "success": true,
  "code": "OK",
  "message": "",
  "data": {"heartbeatSeconds": 30, "leaseSeconds": 90}
}
```

INVOKE 的 `data` 是动作返回值。错误时 `success=false`，`code/message` 描述原因，`data=null`。鉴权失败为 HTTP 401，网关标识不匹配为 403，上报地址格式无效为 400，过期心跳或在线实例动作定义冲突为 409。收到过期心跳响应后发送 REGISTER；在线实例必须提供相同动作契约，改契约前应先下线旧实例。

### 请求与响应签名

请求头包含：

| 头 | 值 |
| --- | --- |
| X-Yicore-Key | 注册方 Access Key |
| X-Yicore-Timestamp | UTC Unix 毫秒时间，允许前后 5 分钟偏差 |
| X-Yicore-Nonce | 16–64 位随机字符串，字符限定为字母、数字、下划线、短横线，建议 UUID |
| X-Yicore-Signature | HMAC-SHA256 签名的无填充 Base64URL |

用 Secret **Base64URL 解码后的字节**作为 HMAC 密钥。签名原文为以下六行，以单个 `\n` 连接，末尾无换行：

```text
yicore-gateway/2
REQUEST
<Access Key>
<Timestamp>
<Nonce>
<原始 HTTP body 的 SHA-256 小写十六进制>
```

响应使用同一请求的 Key、Timestamp、Nonce，将第二行改为 `RESPONSE`，最后一行改为响应原始字节摘要，并把结果放在响应头 `X-Yicore-Signature`。客户端必须先验签，再校验版本和 requestId。尚未通过鉴权的错误响应没有签名，不能当作可信的注册成功结果。传输中的 JSON 字节与签名时必须完全一致；不要在签名后重新排版 JSON。生产接入可使用 HTTPS 保护内容隐私。

平台的管理请求随机数在共享数据库保留 10 分钟；Java 接入端对调用随机数在当前实例内保留 10 分钟，拒绝重复执行。业务需要跨实例、跨重启幂等时，应使用业务订单号等稳定键在自己的数据层保证。

## 画布与执行

左侧业务网关卡片按网关名称展示。拖入后选触发动作及实例路由：

| JSON routeStrategy | 行为 |
| --- | --- |
| ROUND_ROBIN | 默认轮询，共享数据库中的网关序号保证多个 YiCore 实例共同分发 |
| RANDOM | 从当前在线实例随机选一个 |
| FIRST | 选择按 instanceId 排序的首个在线实例 |
| LAST | 选择按 instanceId 排序的最后一个在线实例 |

```json
{"subjectCode":"order_gateway","actionCode":"lookup","routeStrategy":"ROUND_ROBIN","failOnError":true}
```

流程只持有网关标识和动作配置，不包含密钥或实例地址。平台运行时读取当前启用配置和在线租约；没有在线实例就失败。出站调用使用现有统一 HTTP 传输，固定已验证 DNS 地址、禁止重定向，并限制响应大小。超时取剩余流程预算与 30 秒中的较小值。调用超时或失败不自动重试，避免业务动作重复；平台超时不等于已撤销业务应用中正在执行的方法。

发布时，动作配置和依赖清单固定 `actionContractHash`：包含动作代码、返回值是否为 void，以及参数名、类型、必填、默认值和枚举；显示名称、说明、参数和枚举排序不影响摘要。流程/组件执行准入、平台实际选路后，以及接入端调用业务方法前都会核对契约。契约变化时拒绝执行并要求重新校验、发布，不能通过 `failOnError=false` 跳过。INVOKE 的 `payload` 必须携带 `actionCode`、`actionContractHash` 和 `params`；接入端缺少或不匹配摘要时返回带签名的 HTTP 409 / `CONTRACT_MISMATCH`，不会调用业务方法。

当前协议为 `yicore-gateway/2`，接入端在业务执行前检查动作契约摘要。摘要算法由零运行时依赖的 `GatewayActionContract.hash` 定义：SHA-256 对域标识 `yicore-action-contract/1`、动作代码、void 布尔文本、参数数量以及按名称排序的参数字段逐项编码，每项为四字节大端 UTF-8 字节长度和内容。参数字段依次为名称、类型、必填布尔文本、默认值、枚举数量、去重排序后的枚举值；参数名和枚举值均采用 Java String 的 UTF-16 码元字典序。布尔值使用小写 `true` / `false`，数量使用十进制文本；默认值为 null 或按 Java `String.isBlank()` 判定为空白时编码为空串。最终摘要使用 64 位小写十六进制。非 Java 接入端应按此算法实现并与 Java SDK 的摘要作互操作验证。

## 接入端的网络资源边界

Java SDK 使用 8 个 RPC 工作线程和 64 个排队槽位。工作线程开始处理请求后，请求头与请求体合计最多读取 5 秒；持续滴送字节不会续期。缺少认证头或 Access Key 不匹配会在读体前拒绝。响应写入和关闭请求流也有独立的 5 秒期限。完整读取后的业务动作不受这两个网络期限中断；动作应自行约束业务耗时与副作用。

每个 `GatewayClient` 独立保留已认证请求的 nonce，至少覆盖完整 600 秒防重放窗口；动作完成也不会提前释放。`Config` 必须显式传入 `nonceCapacity`，允许 1–1,000,000 条；`DEFAULT_NONCE_CAPACITY` 为 100,000 条，例如 `new GatewayClient.Config(platformUrl, gatewayCode, instanceId, endpoint, bindHost, port, accessKey, secret, 150_000)`。容量应大于“目标峰值请求率 × 600 秒”，并留出突发、有效期边界和时钟回拨余量。默认值对应约 166 次/秒的窗口平均上限，不是 SDK 吞吐保证；200 次/秒可先按 150,000 条规划，再用实际动作做持续至少一个完整窗口的验收。

缓存满时，新请求在执行动作前返回带签名的 HTTP 503、错误码 `NONCE_CAPACITY_EXCEEDED`；重复 nonce 仍返回 409 / `REPLAY`。只清理已到期记录，不因容量不足淘汰仍有效的 nonce；时钟回拨时保留期会保守延长。排查该错误应检查窗口调用量与 `nonceCapacity`，增加工作线程不能解除此限制。调大容量会增加宿主内存使用，最多一百万条只是配置上限，须结合宿主内存验收；不要缩短防重放时间或自动重试业务动作来掩盖容量不足。

尚未发送首字节的连接由 JDK 管理，不占 SDK 工作线程。生产宿主进程应在启动时设置 `-Djdk.httpserver.maxConnections=128 -Dsun.net.httpserver.idleInterval=5`，限制已接受连接总数和首字节前的空闲时间；反向代理或防火墙仍应仅允许平台访问 RPC 入口。这两个属性在 JDK HTTP 服务首次初始化时读取，SDK 不会在运行中修改宿主 JVM 的全局属性。宿主同时使用其他 JDK HTTP 服务时，应统一核定连接预算，详见 [JDK HTTP 服务配置](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.httpserver/module-summary.html)。

## 示例

完整可运行应用见 [examples/demo-action](../examples/demo-action)，启动步骤见 [examples/README.md](../examples/README.md)。

注册与路由参考 XXL-JOB 2.4.2 官方实现：[主动注册与续约](https://github.com/xuxueli/xxl-job/blob/2.4.2/xxl-job-core/src/main/java/com/xxl/job/core/thread/ExecutorRegistryThread.java)、[轮询](https://github.com/xuxueli/xxl-job/blob/2.4.2/xxl-job-admin/src/main/java/com/xxl/job/admin/core/route/strategy/ExecutorRouteRound.java)、[随机](https://github.com/xuxueli/xxl-job/blob/2.4.2/xxl-job-admin/src/main/java/com/xxl/job/admin/core/route/strategy/ExecutorRouteRandom.java)。本实现使用奕枢自己的 JSON 契约、鉴权与租户模型，不依赖 XXL-JOB 的 RPC。
