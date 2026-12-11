# 用户短信与回执轮询 Demo

在业务组件中新建并导入 [component.json](component.json)，依赖数据操作 `demo_http_user_profile` v1 和独立演示短信网关 `demo_sms`。

## 数据操作

1. 数据连接：HTTP，基础地址 `https://dummyjson.com`，环境 `demo`，无需鉴权。
2. 数据操作：`demo_http_user_profile`，GET `/users/${userId}`，超时 5000 毫秒，无分页、无重试。
3. 输入字段 `userId` 为必填文本；输出 `data` 为必填对象，包含必填文本 `firstName`、`lastName`、`phone`。
4. 预览用户编号 `1` 后发布 v1。HTTP 地址与鉴权均在数据连接管理。

Mock 来源：[DummyJSON users](https://dummyjson.com/docs/users)。

## 运行

在“业务组件 → 组件目录 → 演示 · 用户短信与回执轮询 → 查看与调用”使用默认值执行。

```json
{
  "userId": "1",
  "content": "YiCore 演示通知，仅模拟发送",
  "pollCount": 3
}
```

`pollCount` 可设为 1–5。每次执行获取一个用户、模拟发送一条短信，再连续查询指定次数；查询之间没有定时等待。

## 节点与数据流

主画布：组件输入 → HTTP 获取 mock 用户 → JSON 取手机号并清洗 → 检查手机号非空 → 准备短信内容 → 演示短信网关（发送短信）→ 次数循环 → 按状态去重回执 → 组件输出。手机号为空走失败终止分支。

循环体：循环输入 → 演示短信网关（查询短信状态）→ 多路分支 → 记录查询序号与回执 → 循环输出。`SIMULATED` 正常记录；`NOT_FOUND` 与未知状态分别终止。查询序号通过循环下标加 1 得到。

共 17 个节点、10 种协议节点类型：START、END、DATA、MAP、IF、ATOMIC、FOR、SWITCH、COLLECTION、HALT。其中 ATOMIC 同时演示变量赋值与网关动作。清洗包含 JSON_GET、TRIM；计算包含 ADD、TO_INTEGER。

循环体只通过显式输入接收消息编号，返回每次查询的 `attempt/messageId/status/demo`。输出同时保留全部回执及按状态去重的列表。

## 演示网关

使用[独立短信应用](../sms-gateway/README.md)的 `send` 和 `status` 动作。发送、查询路由均为 FIRST，当前演示只运行一个实例。回执存于该实例内存，重启会清空；多实例部署需共享回执存储或保持消息路由一致。

当前网关固定返回 `SIMULATED`，不会演变为送达状态，因此使用有次数上限的循环。`demo: true` 表示模拟发送，不会发出真实短信，也不代表运营商已送达。
