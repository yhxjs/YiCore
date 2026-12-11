# YiCore Webhook Python Demo

当前使用方为 `__CONSUMER_CODE__`，算法套件为 `__CRYPTO_SUITE__`，YiCore 接收公钥已写入脚本。

将与已配置使用方公钥匹配的 PKCS#8 PEM 私钥保存为 `consumer-private-key.pem`，然后执行：

```shell
python -m pip install -r requirements.txt
python webhook_crypto_demo.py
```

可将业务 JSON 文件作为第二个参数传入；脚本只输出请求头和完整信封，不发送网络请求。
