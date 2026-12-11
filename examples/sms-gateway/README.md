# 独立短信网关 Demo

`demo_sms` 从平台内的短信示例拆出为独立 Java 应用，只依赖 `yicore-gateway-client`。YiCore 负责注册方、鉴权和路由；本应用运行短信动作，并通过奕枢 HTTP JSON RPC 主动注册、每 30 秒续约，正常退出时下线。

## 初始化注册方

在项目根目录的 `.env` 设置：

```dotenv
YICORE_DEMO_SMS_ENABLED=true
YICORE_DEMO_SMS_KEY=<随机 Access Key>
YICORE_DEMO_SMS_SECRET=<Base64URL 编码的 32 字节随机密钥>
```

需先配置 `YICORE_INTERACTION_MASTER_KEY`。可用 PowerShell 生成随机凭证：

```powershell
'gw_' + [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(18)).TrimEnd('=').Replace('+', '-').Replace('/', '_')
[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).TrimEnd('=').Replace('+', '-').Replace('/', '_')
```

开启后，YiCore 启动时在默认平台空间创建一次“演示短信网关”注册方，密钥加密保存。已有同名标识 `demo_sms` 时保留其配置、停用状态和凭证。注册方不预置实例或动作，这些信息必须由本应用携带正确凭证上报。

## 构建并启动

从项目根目录执行，使用 Java 21 或以上：

```powershell
.\mvnw.cmd -pl yicore-server -am install '-DskipTests'
.\mvnw.cmd -f examples/sms-gateway/pom.xml package
docker compose build yicore-server
docker compose up -d --force-recreate --no-deps --wait yicore-server yicore-ui
docker compose --env-file .env -f examples/sms-gateway/compose.yaml up -d --build
```

应用有自己的 `pom.xml`、Dockerfile 和 Compose 项目，不加入平台的依赖或主构建。Compose 连接本地 YiCore 已创建的 `yicore_default` 网络，实例标识为 `sms-demo-1`，上报地址为 `http://sms-gateway:9091/yicore/rpc`，宿主机 RPC 端口为 `127.0.0.1:9091`。

也可在独立业务服务器上运行 jar，配置以下环境变量：

| 变量 | 说明 |
| --- | --- |
| `YICORE_PLATFORM_URL` | YiCore Server API 地址，例如 `http://localhost:8714` |
| `YICORE_GATEWAY_KEY` / `YICORE_GATEWAY_SECRET` | 与注册方一致的凭证 |
| `YICORE_GATEWAY_ENDPOINT` | YiCore 能访问的完整 RPC 地址 |
| `YICORE_GATEWAY_INSTANCE` | 实例标识，默认 `sms-demo-1`；多实例须不同 |
| `YICORE_GATEWAY_PORT` / `YICORE_GATEWAY_BIND` | 默认 `9091` / `0.0.0.0` |

```sh
java -Djdk.httpserver.maxConnections=128 -Dsun.net.httpserver.idleInterval=5 -jar examples/sms-gateway/target/sms-gateway-0.1.0.jar
```

## 查看与调用

打开 **业务接入 → 网关注册方**，展开“演示短信网关”，可查看实例 IP、调用地址、在线状态、最近心跳和两个动作。业务组件画布左侧会出现该网关，拖入后选择动作：

| 动作 | 输入 | 输出 |
| --- | --- | --- |
| `send` 发送短信 | 必填 `phone`；可选 `template`（`LOGIN` / `ORDER`）、`content` | `msgId`、手机号、模板、`status: SIMULATED`、`demo: true`、实例标识 |
| `status` 查询短信状态 | `messageId`，取上一步返回的 `msgId` | 对应模拟回执；不存在则返回 `status: NOT_FOUND` |

Demo 只模拟发送，不连接短信供应商。每个实例在内存中保存最近 1000 条回执，重启清空；当前单实例可以直接串联发送和查询。多实例查询需要命中保存回执的实例，真实业务应使用共享存储。

页面重置密钥后，需要把新 Secret 同步到根 `.env` 的 `YICORE_DEMO_SMS_SECRET` 并重新创建 demo 容器；YiCore 重启不会把旧密钥覆盖回来。

```powershell
docker compose --env-file .env -f examples/sms-gateway/compose.yaml logs --tail 30
docker compose --env-file .env -f examples/sms-gateway/compose.yaml down
```

关闭 demo 初始化可将 `YICORE_DEMO_SMS_ENABLED` 设为 `false`；已有注册方仍可在页面管理。协议详见 [网关接入文档](../../docs/spi-action-plugin.md)。
