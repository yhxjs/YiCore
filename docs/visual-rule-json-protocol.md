# 可视化规则 JSON 通信协议 2.0

业务流程与业务组件共用 `FlowDocument`。HTTP 请求中的 `document` 是 JSON 对象，`documentVersion` 固定为 `"2.0"`。服务端拒绝字符串文档和额外协议字段。

## 文档结构

```json
{
  "documentVersion": "2.0",
  "inputSchema": { "type": "object", "properties": { "name": { "type": "string" } }, "required": ["name"] },
  "outputSchema": { "type": "object", "properties": { "name": { "type": "string" } }, "required": ["name"] },
  "nodes": [
    { "id": "start", "name": "输入", "kind": "START", "x": 280, "y": 80, "inputs": {} },
    { "id": "end", "name": "输出", "kind": "END", "x": 280, "y": 300, "inputs": { "name": { "kind": "INPUT", "path": ["name"], "steps": [{ "function": "TRIM", "version": 1 }] } } }
  ],
  "edges": [{ "id": "start_end", "source": "start", "target": "end", "port": "NEXT" }]
}
```

`nodes` 和 `edges` 是唯一执行拓扑来源；`x/y` 只用于布局。没有连线的节点可保存为草稿，校验与发布会拒绝未连通结构。创建空画布时 `edges` 为空；添加节点、删除节点和拖动位置不推导连线。

节点 id 以英文字母开头，后接字母、数字、下划线，最多 64 字符。包括子画布在内的所有 id 全局唯一，总节点数最多 200；每个画布最多 600 连线。每个画布保留一个 START 和 END，终止路径可以不经过 END。普通跳转不能形成环；循环使用独立的结构化循环体。

首次进入画布或切换循环层级时，以正常缩放定位到当前层的输入节点，窄画布按输入节点宽度适当缩放；手动“适应画布”查看全图。节点列表与画布统一显示名称、ID 和副标题，业务网关的副标题直接显示已选动作名称。两处搜索均支持名称、ID 和动作，只查找当前画布层级；列表点击或画布搜索结果可定位节点。小地图位于画布右上角，显示当前层的节点、连线与视口，支持点击、拖动及方向键导航，窄画布默认收起，展开后搜索框会自动换行避让。进入循环体后，搜索与小地图同步切换，顶部以“组件画布 › 循环节点名称 › …”导航，每层名称下方显示节点 ID；这些浏览操作不改变 JSON 中的节点坐标和连线。

可选 `limits` 沿用执行预算对象，限额只能收紧。公开输入输出使用已有的字段契约；对象不接收未声明字段，输出仅返回声明字段。

## 节点和连接

| kind | 专用字段 | 出口 |
| --- | --- | --- |
| START / END | END 的 `inputs` 绑定公开输出 | START: NEXT；END: 无 |
| MAP | `outputSchema`、`inputs` | NEXT |
| DATA | `operationCode`、`operationVersion`、`inputs` | NEXT |
| COMPONENT | `componentCode`、`componentVersion`、`inputs` | NEXT |
| IF | `condition` | TRUE、FALSE |
| JUMP | 无 | NEXT |
| COLLECTION | `collection`、`outputSchema`、`inputs`、可选 `condition` | NEXT |
| ATOMIC | `capability`、`config`、`inputSchema`、`inputs`、`outputSchema` | NEXT |
| SCRIPT | `script: {code,version,language}`、`inputSchema`、`inputs`、`outputSchema` | NEXT |
| FOR / WHILE / ITERATOR | `loop`，WHILE 另需 `condition` | NEXT（循环完成后） |
| SWITCH | `selector`、`cases` | 每个 cases 值，以及 DEFAULT |
| BREAK | 只允许在循环体内 | 无 |
| HALT | `haltStatus: SUCCESS / FAILED`；成功时 `inputs` 绑定公开输出 | 无 |

业务流程允许 START、END、MAP、DATA、COMPONENT、IF、JUMP。其余能力在组件内部使用，通过公开组件契约供业务流程复用。每个出口最多一条连线；IF 两个出口和 SWITCH 所有出口必须连接。循环子画布只能连接本画布节点。

业务组件可通过 ATOMIC 的 `capability: "decisionTable"` 保存独立决策表资产，定义放在 `config.decisionTable`。决策表协议标记为 `YICORE_DECISION_TABLE_V1`，包括 `inputColumns`、`outputColumns`、`defaultOutputs`、`hitPolicy` 和 `rules`。每条规则保存 `ruleId`、字段条件、输出、静态 `reason` 和 `resultCode`。命中策略为 `UNIQUE`、`FIRST_MATCH` 或 `ALL_COLLECT`；规则数组顺序决定首条命中优先级。输入输出 Schema 必须与列定义一致，规则数量最多 98，列最多 16。

## 字段绑定与条件

| kind | 含义 | 示例 |
| --- | --- | --- |
| CONSTANT | JSON 固定值（字符串永远是字面量） | `{"kind":"CONSTANT","value":3}` |
| INPUT | 本画布的显式输入 | `{"kind":"INPUT","path":["customer","name"]}` |
| NODE | 所有入站路径都已执行的节点输出 | `{"kind":"NODE","nodeId":"load","path":["result","id"]}` |
| ITEM | 当前列表记录／迭代项 | `{"kind":"ITEM","path":["id"]}` |
| INDEX | 当前循环下标，从 0 开始 | `{"kind":"INDEX","path":[]}` |
| OBJECT | 逐字段构造对象 | `{"kind":"OBJECT","fields":{"name":{"kind":"INPUT","path":["name"]}}}` |

可附加 `hasDefault/defaultValue` 和有序 `steps`。缺失与显式 null 保持区分；敏感来源不能通过映射移除敏感标记。引用路径是 JSON 数组，不解析表达式。

清洗与映射的字段处理按 `steps` 顺序执行，最多 16 步。界面按 JSON、数值运算、文本清洗、类型转换、日期处理分组，并支持搜索。

`JSON_GET` 从 JSON 文本、对象或列表取值。`path` 使用 JSON Pointer：`/items/0/price` 表示第一个元素的 price；空字符串表示根值，键中的 `/` 和 `~` 分别写作 `~1` 和 `~0`。`schema` 声明取值结果类型与结构，路径不存在、JSON 无效或类型不符时失败，输出对象按声明字段投影。

`ADD`、`SUBTRACT`、`MULTIPLY`、`DIVIDE`、`MODULO` 将上一步结果作为左侧数值，`operand` 使用固定数值或当前路径可用的数值字段绑定。运算参数不允许再嵌套处理步骤，复杂参数先用映射节点计算。除零失败；除法保留最多 12 位小数、四舍五入，并继续受安全数值精度限制。

```json
{
  "kind": "INPUT",
  "path": ["payload"],
  "steps": [
    { "function": "JSON_GET", "version": 1, "path": "/items/0/price", "schema": { "type": "number" } },
    { "function": "MULTIPLY", "version": 1, "operand": { "kind": "INPUT", "path": ["quantity"] } },
    { "function": "ROUND", "version": 1, "digits": 2 }
  ]
}
```

条件使用 `logic: RULE / AND / OR / NOT`。RULE 包含 `left`、`operator`、可选 `right`；分组包含 `children`。运算符为 EQ、NE、GT、GE、LT、LE、CONTAINS、STARTS_WITH、ENDS_WITH、IS_NULL、NOT_NULL、EMPTY、NOT_EMPTY。SWITCH 的 selector 为必填文本引用，cases 是互不重复的文本值，DEFAULT 为保留出口。

## 原子能力

画布新建、复制和提取组件时，节点 ID 使用 `类型字母_6位随机码`，随机码由小写字母和数字组成，并在整张画布（含循环体）内检查唯一性。例如 `M_a3f9k2`。固定字母为：START=S、END=E、MAP=M、COMPONENT=C、DATA=D、IF=I、JUMP=J、COLLECTION=L、ATOMIC=A、SCRIPT=P、FOR=F、WHILE=W、ITERATOR=T、SWITCH=X、BREAK=B、HALT=H。ID 保存在节点、连线端点和字段引用中，不随显示名变化。

`GET /api/engine/component/list` 动态返回当前 RuntimeComponent 注册表，包含 `configSchema` 和 `authoring`。内部编译辅助能力标记为不可创作；自定义注册能力自动出现，不需要前端增加白名单。`GET /api/engine/action/subjects` 返回当前租户已授权业务应用通过 HTTP RPC 注册的网关、动作及参数，画布为每个网关生成可拖拽项，拖入后选择动作与 `routeStrategy`（`ROUND_ROBIN`、`RANDOM`、`FIRST`、`LAST`）。注册方鉴权配置、实例 IP 与心跳均在“业务接入 → 网关注册方”维护，详见[网关接入协议](spi-action-plugin.md)。

ATOMIC 的 inputSchema 描述需要绑定的配置值，inputs 给出取值方式；config 保存固定配置。普通能力将绑定值写入同名配置字段，actionTrigger 的绑定值写入 params 对象。绑定值在执行时覆盖相同固定配置字段。HTTP 统一在数据连接维护地址和鉴权，在数据操作配置请求并发布，通过 DATA（获取数据）节点选择固定版本；不提供独立的 HTTP 原子能力。动作固定 subjectCode/actionCode，返回是否 void 从服务端注册元数据确定。

`decisionTable` 仅能用于业务组件实现画布，其组件调用契约由规则表列定义生成；业务流程不直接嵌入决策表定义，而是引用已发布的固定版本业务组件。

能力与脚本统一将返回值置于 outputSchema 的 result 字段，可以是标量、对象、数组或可空值；void 动作需声明可空 result。消费者只引用已声明的结果字段。自定义 RuntimeComponent 收到实际 JSON 配置，输入文本按字面值处理。

## 循环

```json
{
  "kind": "FOR",
  "loop": {
    "times": { "kind": "CONSTANT", "value": 3 },
    "maxIterations": 100,
    "body": { "documentVersion": "2.0", "inputSchema": { "type": "object" }, "outputSchema": { "type": "object" }, "nodes": [], "edges": [] }
  }
}
```

上例仅展示循环专用字段，完整节点仍需 id/name/x/y/inputs，循环体需编排 START、END 与处理节点。

FOR 的 times 为非负整数绑定；ITERATOR 使用 source 列表绑定，当前记录以 ITEM 引用；WHILE 将 body.inputSchema 作为状态，首次由循环节点的 inputs 提供，每轮用 body.outputSchema 的结果更新状态并重新判断 condition（其 INPUT 指向当前状态）。状态输出必须满足状态输入契约。

循环节点输出为 `{"items":[每轮输出]}`；零次循环返回空数组，BREAK 不收集被中断轮次。每个循环上限 1–1000 次，超限失败而非截断，嵌套最多 8 层并受整次执行预算限制。循环体不能隐式读取外层节点，通过显式 inputs 传入需要的字段。

## 保存、校验、发布与执行

业务流程使用 `/api/engine/flows`；业务组件使用 `/api/engine/business-components`，组件内部规则操作位于 `/{id}/rules`。保存提交完整 document 和修订号；校验返回 success、diagnostics、documentHash 和 compiledHash；发布须提交当前校验结果。租户、资源使用授权、不可变版本及回归约束继续由服务端校验。

运行结构由 JSON 图编译为内部执行 IR；内部 IR 不是第二种创作入口。样例试跑为 DATA、COMPONENT、ATOMIC 和 SCRIPT 节点提交按节点 id 索引的 mocks（包括循环体节点），实际运行条件、清洗和循环而不调用外部依赖。发布后的组件调用执行真实能力。结果仍使用现有 JSON 响应封装。
