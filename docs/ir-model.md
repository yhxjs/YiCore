# YiCore IR 模型

**简体中文** · [English](ir-model_EN.md)

业务 FlowDocument 是唯一创作模型；YiCore IR 是服务端生成、校验和执行的产物。当前 schema 版本为 `1.1`，文档由 `schemaVersion`、`chain`、`limits` 和可选 `ui` 组成。

## 文档结构

```json
{
  "schemaVersion": "1.1",
  "chain": {
    "code": "order-check",
    "name": "Order check",
    "version": "1",
    "root": { "id": "root", "type": "THEN", "children": [], "extensions": {} },
    "variables": []
  },
  "limits": {
    "timeoutMs": 30000,
    "maxIterations": 1000,
    "maxParallelism": 16,
    "maxDepth": 32,
    "maxNodeExecutions": 10000,
    "maxContextBytes": 10485760
  },
  "ui": {
    "positions": {},
    "notes": {},
    "collapsedNodeIds": [],
    "viewport": { "x": 0, "y": 0, "zoom": 1 },
    "annotations": [
      {
        "id": "annotation:review",
        "text": "复核此分支",
        "position": { "x": 320, "y": 180 },
        "scopeOwnerNodeId": null
      }
    ]
  }
}
```

节点 `id` 在整份文档内唯一。运行语义由 `chain` 与 `limits` 决定；`ui` 只保存坐标、视口、折叠状态和注释，不参与语义哈希。

`ui.annotations` 是可选的纯界面文字备注集合。每条备注包含不与节点 ID 冲突的稳定 `id`、最长 255 字符的 `text`、有限坐标 `position` 和可空的 `scopeOwnerNodeId`；非空所有者必须引用 `FOR`、`WHILE` 或 `ITERATOR` 节点。该集合不参与执行、发布门禁或语义哈希。

## 节点类型

| 类型 | 语义 |
| --- | --- |
| `COMPONENT` | 调用已注册 Runtime 组件及其结构化配置 |
| `THEN` | 按顺序执行子节点 |
| `WHEN` | 并行执行分支，按 `ALL`、`ANY` 或 `FIRST_COMPLETED` 完成策略汇合 |
| `IF` | 条件节点与 then/else 分支 |
| `SWITCH` | 条件选择、命名 case 与默认分支 |
| `FOR` | 固定次数循环 |
| `WHILE` | 条件循环 |
| `ITERATOR` | 遍历上下文集合路径 |
| `PRE` | 先执行前置子节点，再执行主体 |
| `TRY` | 主体、匹配错误的 catch 和可选 finally |
| `BREAK` | 退出当前或指定循环 |
| `SCRIPT` | 调用精确脚本编码、版本和函数库版本 |
| `COMPONENT_REF` | 调用精确业务组件版本，只公开输入输出 |
| `HALT` | 以明确状态终止链执行 |

节点可声明 resilience、错误处理器和 `extensions`。编译器会拒绝不适用于该节点类型的字段、缺失关系、重复 ID、无效引用和不可达结构。


`WHEN` 的每个分支读取独立的父上下文快照。`ALL` 等待所有分支成功后按 IR 分支顺序合并；`ANY` 选择首个成功完成的分支；`FIRST_COMPLETED` 选择首个完成的分支，包括失败。选中分支后取消其余分支，`ANY` 与 `FIRST_COMPLETED` 仅合并获胜分支的上下文修改。`ALL` 的 `FAIL_FAST` 会在首个失败时取消其余分支。

嵌套 `WHEN` 保持相同的完成策略。父分支等待子分支期间暂停并行许可，子分支在独立虚拟线程上竞争槽位，父分支正常继续执行前恢复许可。这样即使调用方传入的固定线程池已被父分支占满，也能执行嵌套分支；顶层分支仍使用调用方的 executor，Runtime 不会关闭它。许可获取、恢复与分支等待均受取消和截止时间约束。取消或超时后的 `TRY.finally` 也必须恢复暂停的许可，并使用独立的有界清理截止时间；槽位一直不可用时清理失败，不会绕过并行上限。

调用映射统一使用相对字段名：`inputMap` 的键是被调方输入字段，值是调用方上下文路径；`outputMap` 的键是返回值中的相对路径，值是调用方写入路径。`SCRIPT` 和原子 `COMPONENT` 使用 `value` 映射整个返回值；`COMPONENT_REF` 使用 `output` 映射完整公开输出，其余键为公开字段名。映射键不添加 `input.`、`output.` 或 `result.` 命名空间前缀。

## 变量与上下文

变量声明包含：

- `path`：`input.*`、`vars.*` 或 `output.*` 下的声明路径。
- `type`：`string`、`number`、`boolean`、`json` 或 `list`。
- `direction`：`INPUT`、`LOCAL` 或 `OUTPUT`。
- `required`：仅输入变量可要求调用方提供值。
- `defaultValue`：必须与变量类型一致。
- `mergePolicy`：并行写冲突的合并策略。
- `customStrategy`：`CUSTOM` 策略的稳定注册名。

表达式读取使用 `$.input`、`$.vars` 和 `$.output` 命名空间。并行汇合支持 `REJECT`、`FIRST`、`LAST`、`LIST`、`SUM`、`MIN`、`MAX` 和 `CUSTOM`。未知自定义策略、跨方向写入和不匹配的默认值会阻止发布。

## 执行限制

| 限制 | 默认值 | 硬上限 |
| --- | ---: | ---: |
| `timeoutMs` | 30,000 | 600,000 |
| `maxIterations` | 1,000 | 100,000 |
| `maxParallelism` | 16 | 128 |
| `maxDepth` | 32 | 128 |
| `maxNodeExecutions` | 10,000 | 1,000,000 |
| `maxContextBytes` | 10 MiB | 100 MiB |

创作策略可以把可选上限限制得更低，但不能超过 Runtime 硬上限。

`maxParallelism` 限制实际执行的分支数，等待嵌套分支的父节点不占槽位。槽位不足时分支会排队，因此 `ANY` 与 `FIRST_COMPLETED` 的获胜分支取决于实际调度与完成顺序，不保证固定分支获胜。

## 版本、哈希与发布

保存只更新业务文档草稿。校验时，编译成功会生成不可变执行版本；该版本还须通过平台校验后才可发布。语义哈希覆盖可执行 IR，不覆盖纯 UI 元数据。发布时必须固定所有 `SCRIPT` 与 `COMPONENT_REF` 的精确版本，并保证引用闭包完整、无循环引用、资源均可用。

执行记录保存链版本和编译哈希，因此草稿变化不会改变已运行或正在运行的快照。发布新版本或回滚只影响后续获取的新 Registry 快照。

完整有效样例位于 `yicore-runtime/src/test/resources/ir/all-nodes.json`，无效 UI 用例位于同目录的 `invalid-ui-cases.json`。
