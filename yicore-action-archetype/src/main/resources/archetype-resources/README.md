# ${artifactId}

独立业务应用的奕枢 HTTP RPC 网关，网关标识 `${subjectCode}`，公开动作 `ping`。

依赖 `com.yicore:yicore-gateway-client`，不需要将业务代码加入 YiCore Server。Java 21；平台版本由 `yicore.revision` 指定。

1. 在 YiCore **业务接入 → 网关注册方** 创建 `${subjectCode}`，保存 Key / Secret。实例启动时会主动注册并上报完整 HTTP 调用地址，无需在平台逐台配置。
2. 在业务应用的启动生命周期中创建接入端：

```java
var client = new com.yicore.gateway.GatewayClient(
    new com.yicore.gateway.GatewayClient.Config(
        System.getenv("YICORE_PLATFORM_URL"), "${subjectCode}",
        System.getenv("YICORE_GATEWAY_INSTANCE"), System.getenv("YICORE_GATEWAY_ENDPOINT"),
        "0.0.0.0", Integer.parseInt(System.getenv("YICORE_GATEWAY_PORT")),
        System.getenv("YICORE_GATEWAY_KEY"), System.getenv("YICORE_GATEWAY_SECRET")
    ), new ${subjectClass}ActionService());
client.start();
// 在应用销毁生命周期中调用 client.close()。
```

3. 在同一注册方页面展开查看 IP、在线状态、心跳和动作。画布按网关名称展示，拖入后选择 `ping` 和实例路由。

多实例需要不同的 instanceId 和地址，相同的凭证、网关标识和动作定义。注解方法必须公开，返回值可序列化为 JSON。已有业务 Spring Bean 也可直接传给 GatewayClient。
