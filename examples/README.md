# YiCore 示例

**简体中文** · [English](README_EN.md)

[sms-gateway](sms-gateway/README.md) 是独立短信网关 demo，包含模拟发送、状态查询和独立 Docker 启动配置。开启 demo 配置后，YiCore 启动时会创建 `demo_sms` 注册方，业务应用再主动注册实例与动作。

`demo-action` 是独立启动的业务网关应用，通过自定义 HTTP RPC 主动向 YiCore 注册 `demo_echo` 网关，提供 `echo` 与 `notify` 动作。它不加入平台服务端的依赖。

## 构建与启动

Java 21 环境中执行：

```sh
mvn -pl yicore-gateway-client -am install -DskipTests
mvn -f examples/demo-action/pom.xml package
```

在 **业务接入 → 网关注册方** 新建 `demo_echo`，保存并复制接入凭证。调用地址由业务应用启动时主动上报，无需在平台填写。

配置应用环境变量：

| 变量 | 示例 / 说明 |
| --- | --- |
| YICORE_PLATFORM_URL | `http://127.0.0.1:8714`，YiCore Server API 地址 |
| YICORE_GATEWAY_KEY | 页面生成的 Access Key |
| YICORE_GATEWAY_SECRET | 页面一次性显示的 Secret |
| YICORE_GATEWAY_INSTANCE | `demo-1`，每个进程独立标识 |
| YICORE_GATEWAY_ENDPOINT | `http://10.0.0.12:9090/yicore/rpc`，实例注册时上报、YiCore 能够访问的完整调用地址 |
| YICORE_GATEWAY_PORT | `9090`，本地监听端口 |
| YICORE_GATEWAY_BIND | 可选，默认 `0.0.0.0` |

```sh
java -Djdk.httpserver.maxConnections=128 -Dsun.net.httpserver.idleInterval=5 -jar examples/demo-action/target/demo-action-0.1.0.jar
```

YiCore 在 Docker 内、示例在宿主机时，应用的 `YICORE_GATEWAY_ENDPOINT` 可设为 `http://host.docker.internal:9090/yicore/rpc`。

启动第二个进程时共用 Key/Secret，改用不同实例标识、端口和调用地址，实例会自动注册，无需修改平台配置。展开注册方后即可看到两个实例。画布拖入“示例回声网关”，选择 `echo` 和轮询策略；返回值中的 `instance` 可以确认请求分发到哪个进程。退出进程会主动下线，异常退出后 90 秒租约失效。

协议、签名和跨语言接入见 [网关接入文档](../docs/spi-action-plugin.md)。
