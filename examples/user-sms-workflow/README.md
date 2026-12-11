# 用户短信通知业务流程 Demo

流程名称：**演示 · 用户短信通知业务流程**。

在“业务流程”中新建流程，通过“JSON 协议”应用 [flow.json](flow.json)，保存、校验并发布。发布后可在[试跑调试](http://localhost:8521/engine/debug)选择该流程。依赖业务组件 `demo_user_sms_polling` v1，以及数据操作 `demo_http_user_profile` v1；组件与网关准备见[短信组件演示](../user-sms-polling/README.md)。

## 流程

流程输入 → 清洗请求与规范业务标记 → 判断是否预查用户。

- 开启预查：HTTP 查询 Mock 用户 → 清洗并校验姓名、手机号非空 → 汇合。
- 关闭预查：通过跳转节点直接汇合。

汇合后 → 调用“用户短信与回执轮询”v1 → 提取首条回执并计算调用次数 → 汇总业务上下文与短信结果 → 流程输出。

流程画布共 **11 个节点、7 种节点类型**，覆盖当前业务流程支持的 START、END、MAP、DATA、COMPONENT、IF、JUMP。循环、网关动作、多路分支、列表去重由调用的组件执行；该组件内部有 17 个节点、10 种类型，两层合计覆盖 12 种不同类型。

预查是演示流程层 DATA 和条件控制的可选步骤，会额外请求一次相同 Mock 用户接口。关闭预查后，短信组件仍按自己的契约获取用户、提取手机号并发送。单次流程只调用一次短信组件、模拟发送一条短信。

## 执行输入

在“试跑调试”选择已发布流程，使用 [input.json](input.json) 执行默认预查分支。其内容如下：

```json
{
  "requestTag": " demo-flow ",
  "userId": "1",
  "content": " YiCore 业务流程演示通知，仅模拟发送 ",
  "pollCount": 3,
  "precheckEnabled": true
}
```

[input-skip-precheck.json](input-skip-precheck.json) 使用用户 2、关闭预查，并查询 5 次回执，覆盖另一条分支与组件查询次数上限。

`requestTag` 会去除首尾空格并转为大写；`userId` 和 `content` 去除首尾空格；`pollCount` 为 1–5。必填字段有默认值，可省略并由契约补齐。

## 输出

- `business`：规范后的业务标记、用户编号、预查开关、查询次数、`plannedGatewayCalls`（一次发送加查询次数，默认 4）。此数字不包含 HTTP 用户查询。
- `notification`：被调用组件的完整公开输出，包括用户、消息编号、模拟发送状态、全部查询回执和去重状态。
- `firstReceipt`：通过 JSON_GET `/0` 从回执数组提取的第一条回执。

这里使用虚构用户和演示短信网关。`SIMULATED`、`demo: true` 表示模拟，不会发送真实短信。循环查询没有等待间隔。可在执行轨迹中查看外层条件路径及组件内部的发送、循环查询步骤。

“样例试跑”使用模拟依赖；“试跑调试”执行已发布流程，实际请求 Mock HTTP 接口和独立的演示网关。
