# YiCore Webhook Java Demo

下载包已写入使用方编码、算法套件和 YiCore 公钥，不包含使用方私钥。

1. 将与已配置使用方公钥匹配的 PKCS#8 私钥保存为 `consumer-private-key.pem`。
2. 执行 `mvn -q compile exec:java`。
3. 标准输出会包含 `X-YiCore-Consumer-Code`、`Content-Type` 和完整 Webhook 请求 JSON，不会发送网络请求。

可选参数：

```shell
mvn -q compile exec:java -Dexec.args="私钥文件路径 业务JSON文件路径"
```

只传一个参数时，该参数表示私钥文件路径；未传参数时默认读取当前目录的 `consumer-private-key.pem`。
