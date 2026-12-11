# YiCore examples

[简体中文](README.md) · **English**

[sms-gateway](sms-gateway/README.md) is a standalone SMS demo with simulated sending, receipt lookup and its own Docker Compose project. When enabled, YiCore initializes the `demo_sms` provider once at startup; the application then registers its instance and actions using the configured credentials.

`demo-action` is an independent HTTP RPC business application exposing the `demo_echo` gateway. Build with Java 21:

```sh
mvn -pl yicore-gateway-client -am install -DskipTests
mvn -f examples/demo-action/pom.xml package
```

Create a `demo_echo` provider under Business access → Gateway providers and save its one-time credentials. Set `YICORE_PLATFORM_URL` to the YiCore Server API address (for example, `http://127.0.0.1:8714`), along with `YICORE_GATEWAY_KEY`, `YICORE_GATEWAY_SECRET`, `YICORE_GATEWAY_INSTANCE`, `YICORE_GATEWAY_ENDPOINT`, and `YICORE_GATEWAY_PORT` in the application's environment. Each instance reports its endpoint during registration; the platform does not require endpoint configuration.

```sh
java -Djdk.httpserver.maxConnections=128 -Dsun.net.httpserver.idleInterval=5 -jar examples/demo-action/target/demo-action-1.0.0.jar
```

Run a second process with the same credentials but a different instance ID, port and endpoint, without changing the platform configuration. For a platform running in Docker and a host application, set the application's `YICORE_GATEWAY_ENDPOINT` to `http://host.docker.internal:9090/yicore/rpc`. Expand the provider row to inspect the instances, then drag its gateway onto the component canvas and select the `echo` action and a routing strategy. The returned `instance` identifies the process handling each call.

See the [HTTP RPC protocol](../docs/spi-action-plugin_EN.md) for registration, signatures and lifecycle rules.
