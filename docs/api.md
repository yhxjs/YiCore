# 奕枢（YiCore）HTTP API

**简体中文** · [English](api_EN.md)

本文描述当前 Controller 与 DTO 的公开契约。部署步骤见[快速开始](quickstart.md)，IR 语义见 [IR 模型](ir-model.md)，安全边界见[安全说明](security.md)。示例使用 Bash 与 `curl`；所有 `YOUR_*` 值均为占位符，必须替换为本地凭证或实际响应值，不要提交真实凭证。

## 地址与 OpenAPI

本地 API 默认地址为 `http://localhost:8714`。`YICORE_SWAGGER_ENABLED` 默认为 `false`，同时控制 `springdoc.api-docs.enabled` 和 `springdoc.swagger-ui.enabled`。本地开发显式设为 `true` 并重启后，可访问：

- [Swagger UI](http://localhost:8714/swagger-ui/index.html)
- [OpenAPI JSON](http://localhost:8714/v3/api-docs)

这两个地址不经过 `/api/*` JWT 过滤器；生产环境保持关闭，启用时由网关限制访问。

## 认证与会话

| 方法与路径 | 请求 | 响应与约束 |
| --- | --- | --- |
| `GET /api/auth/status` | 可不带凭证 | `data.initialized`、`data.authenticated`；会校验已有 Cookie/Bearer 会话，认证存储不可用时返回 503 |
| `POST /api/auth/init` | `X-Bootstrap-Token` 请求头；JSON `username`、`password` | 首次管理员初始化，不自动登录；已初始化返回 409；无效初始化凭证返回 401 |
| `POST /api/auth/login` | JSON `username`、`password`；可选 `deviceId`、`sessionId` | 默认 `data.username`，JWT 只写入 HttpOnly Cookie；`?client=api` 才额外返回 `data.token` |
| `POST /api/auth/refresh` | 已认证会话 | 校验会话未过期、未吊销且账号仍启用后续期 HttpOnly Cookie；响应体不返回 JWT，不改变 `token_version` |
| `POST /api/auth/logout` | 已认证 Cookie 或 Bearer | 推进管理员会话版本，撤销该管理员的所有既有 JWT，并清除 Cookie |
| `GET /api/auth/me` | 已认证会话 | 当前用户、租户、角色、权限和可见菜单 |
| `POST /api/auth/password` | JSON `currentPassword`、`newPassword` | 修改当前用户密码并撤销其已有会话 |

`username` 必填、最长 64 字符；`password` 必填、UTF-8 不超过 72 字节。初始化、管理员创建/重置及自助改密的新密码均至少 12 字符，不得为常见密码或与用户名相同。`deviceId`、`sessionId` 最长 128 字符，只是登录保护范围提示，不是认证因子。

浏览器使用 `yicore_token` Cookie（`HttpOnly`、`SameSite=Strict`、`Path=/`），默认不从登录响应读取或在 localStorage 保存 JWT。`Secure` 由 `yicore.security.cookie-secure` 或服务端识别的 HTTPS 决定；生产部署必须配置 HTTPS 与可信代理。程序化客户端使用 `Authorization: Bearer <token>`；显式 Bearer 优先于 Cookie。`client=api` 登录也会设置 Cookie。失败预算、并发或来源请求限制触发时可能返回 429。

```bash
API_BASE=http://localhost:8714
curl -sS "$API_BASE/api/auth/status"
curl -sS -X POST "$API_BASE/api/auth/init" \
  -H 'Content-Type: application/json' \
  -H 'X-Bootstrap-Token: YOUR_BOOTSTRAP_TOKEN' \
  --data '{"username":"admin","password":"YOUR_ADMIN_PASSWORD"}'
curl -sS -X POST "$API_BASE/api/auth/login?client=api" \
  -H 'Content-Type: application/json' \
  --data '{"username":"admin","password":"YOUR_ADMIN_PASSWORD"}'
API_TOKEN=YOUR_BEARER_TOKEN
```

将登录响应中的 `data.token` 填入 `API_TOKEN`。Bootstrap Token 只用于初始化，不是 API Bearer 凭证。

## 响应、分页与错误

管理 API 返回 `R<T>`：

```json
{"code":200,"msg":"操作成功","data":null,"traceId":null}
```

同时检查 HTTP 状态和 `code`；业务执行还需检查 `data.success`、`data.executionStatus`，`code=200` 不等于链执行成功。成功响应的 `traceId` 通常为空；全局异常处理器的错误响应包含服务端日志关联 `traceId`，JWT 过滤器直接返回的 401 响应可能没有该字段。错误关联编号与 `data.traceId` 执行轨迹编号用途不同，均不用于鉴权或幂等。

| HTTP / `code` | 语义与处理 |
| --- | --- |
| 400 | JSON、参数、业务文档、编译 IR 或发布校验不符合契约；修正请求后重试 |
| 401 | 缺失、失效或撤销的会话，初始化凭证错误，或 Webhook 认证失败 |
| 404 | 链、版本、轨迹或其他资源不存在 |
| 409 | 管理员已初始化，或乐观版本/草稿版本/编译哈希等并发冲突；重新读取状态后校验，不盲目覆盖 |
| 413 / 429 | 请求体超过限制 / 请求或登录预算超过限制 |
| 500 / 503 | 数据操作或服务内部失败 / 认证服务、Registry 等暂不可用；保留错误关联编号用于排查 |

分页 `data` 为 `{"list":[],"total":0,"current":1,"size":10,"pages":0}`。`current` 从 1 开始，默认 1；`size` 默认 10，归一化到 1–100。业务流程列表为 `GET /api/engine/flows?current=1`，支持 keyword 筛选，每页 30 项。对外长整数资源 ID 按响应中的十进制字符串传递，避免 JavaScript 数值精度丢失。

## 业务流程、组件与发布

业务文档是唯一创作来源，IR 由服务端生成。请求与响应以 OpenAPI 为准。

| API | 用途 |
| --- | --- |
| `GET/POST /api/engine/flows` | 查询/创建业务流程 |
| `GET/PUT /api/engine/flows/{id}` | 读取/保存草稿；保存必须携带 revision |
| `POST /api/engine/flows/{id}/validate` | 校验指定 revision；返回 success、diagnostics、version 与 compiledHash，只有成功校验的版本可发布 |
| `POST /api/engine/flows/{id}/publish` | 使用 revision、documentHash、version、compiledHash 发布 |
| `GET /api/engine/flows/{id}/published-contract` | 读取发布版 version/inputSchema/outputSchema |
| `GET /api/engine/flows/{id}/versions` | 业务版本列表 |
| `POST /api/engine/flows/{id}/versions/{version}/restore` | 恢复为草稿，需重新校验发布 |
| `POST /api/engine/flows/{id}/preview` | 受控样例试跑 |
| `POST /api/engine/flows/{id}/extraction/check` | 提取前检查片段并预览组件输入输出 |
| `POST /api/engine/flows/{id}/extraction` | 提取结构完整的片段为业务组件 |
| `/api/engine/flows/{id}/test-cases` | GET 列出、POST 保存加密回归样例；`/run` 按当前 revision 与 documentHash 运行 |
| `/api/engine/business-components` | 查询公开目录、私有草稿与固定版本；创建、保存、发布和调用组件 |
| `/api/engine/business-components/{id}/lifecycle` | 查询或变更组件版本状态；变更需提供 expectedStatus、status 和 reason |

使用说明见[业务画布](business-flow-authoring.md)和[业务组件](business-components.md)。组件私有实现与公开契约使用独立权限。

## 脚本

脚本创作使用不可变版本。保存只修改草稿，校验和发布必须携带已保存的 `id`、`versionNo` 与 `sourceHash`。

| API | 用途 |
| --- | --- |
| `GET /api/engine/script/list` | 分页查询脚本 |
| `GET /api/engine/script/{id}` | 读取脚本及草稿、发布版本状态 |
| `POST /api/engine/script/authoring` | 创建脚本及首个草稿版本 |
| `PUT /api/engine/script/authoring/{id}?optimisticVersion={version}` | 保存草稿；`scriptCode` 和 `language` 创建后不可修改 |
| `POST /api/engine/script/{id}/validate` | 校验指定草稿版本 |
| `POST /api/engine/script/{id}/publish` | 发布已校验的精确版本 |
| `PUT /api/engine/script/enable/{id}?enable=1` | 启停脚本；query 参数 `enable` 必须为 `0` 或 `1` |
| `DELETE /api/engine/script/{ids}` | 删除脚本；逗号分隔 ID，单次最多 500 个 |

流程回归样例也可通过 `DELETE /api/engine/flows/{id}/test-cases/{caseId}?revision={revision}` 删除；流程与组件规则分别使用 `/api/engine/flows/{id}/test-cases` 和 `/api/engine/business-components/{id}/rules/test-cases`。

## 调试与轨迹

管理接口的统一响应消息使用 `msg`，不接受 `message` 别名；调试结果对象中的 `data.message` 是独立业务字段。浏览器登录和会话身份统一使用 `username`。

`POST /api/engine/component/try-run` 的 `cmpData` 只接受 JSON 对象，不能传二次编码的 JSON 字符串。`conditionJudge` 使用 `cmpData.expression`，例如 `{"logic":"RULE","leftPath":"$.input.age","operator":"GE","rightLiteral":18}`；路径必须显式指定 `input` 或 `vars`，不解析 `${...}` 或裸变量名。`vars` 中缺失字段不会回退读取同名 `input`。画布条件继续使用 [JSON 2.0 条件协议](visual-rule-json-protocol.md)。

轨迹详情总是返回 `graphs`、`stepTotal` 和 `hasMore`；无可用图时返回空列表，无后续事件页时返回 `false`。客户端缺少这些字段时报告协议错误，不推断总数或把第一页当成完整轨迹。未采集节点输入输出快照时显示缺失状态。

轨迹详情入口使用 `trace:read`，服务端按资源范围和 `trace:internal:read` 裁剪内部内容。`compiledHash`、`lastEventSequence` 字段始终保留，无内部读取权限时为 `null`；客户端不补造这些值。

```bash
curl -sS -X POST "$API_BASE/api/engine/execute/debug" \
  -H "Authorization: Bearer $API_TOKEN" -H 'Content-Type: application/json' \
  --data '{"chainName":"api-halt","params":{},"traceId":"0123456789abcdef0123456789abcdef"}'
TRACE_ID=YOUR_EXECUTION_TRACE_ID
curl -sS "$API_BASE/api/engine/trace/$TRACE_ID" \
  -H "Authorization: Bearer $API_TOKEN"
```

调试执行已发布链，JSON `chainName` 必填，`params` 可选。可选 `traceId` 必须为 32 位小写十六进制，每次执行生成新的值，用于超时后的轨迹查询，不提供去重。响应含 `traceId`、`chainCode`、`chainVersion`、`compiledHash`、`traceStatus`、`lastEventSequence`、`executionStatus`、`success`、`durationMs`、`message`、`data`、`steps`。执行失败可在成功 HTTP 响应的数据中表达。

| 方法与路径 | 查询参数 |
| --- | --- |
| `GET /api/engine/trace/list` | `current`、`size`、`traceId`、`chainName`、`success`（1/0）、`attentionType`（`ATTENTION`/`FAILED`/`SLOW`/`TRACE_ABNORMAL`）、`sortMode`（`RECENT`/`RISK`）、`operatorName`、`startTimeFrom`、`startTimeTo` |
| `GET /api/engine/trace/summary` | `traceId`、`chainName`、`operatorName`、`startTimeFrom`、`startTimeTo` |
| `GET /api/engine/trace/{traceId}` | 可选 `afterStepOrder`，用于增量步骤查询 |

时间过滤使用 ISO 日期时间。网络/代理超时意味着结果未知，原执行可能继续；先查轨迹再决定是否重新执行，避免重复副作用。

## 节点指标

`GET /api/engine/metrics/node-top` 返回节点热点；`chainCode` 表示节点所属链，`nodeId` 为该链内的节点标识。次数、失败率、平均耗时和 P95 均按 `(chainCode, nodeId)` 聚合，同一逻辑节点跨版本合并，不同链的同 ID 节点分别返回。查询参数 `chainName` 仍筛选根执行链，因此子链节点会显示自己的 `chainCode`。客户端行键必须使用所属链与节点 ID 的组合。

## 数据连接与操作

`/api/engine/connections` 管理独立连接及加密凭证；`/api/engine/data-operations` 管理公开操作、版本和受权配置。保存连接/操作必须绑定 revision；业务流程仅引用操作编码和固定版本。MySQL 单行模式返回完整对象，零行返回 null，多行拒绝。详情见[数据连接与操作](data-connections-and-operations.md)。

## Webhook、异步执行与回调索引

认证材料查询或 nonce 存储不可用时，入站 Webhook 返回 HTTP 503 和普通错误 JSON，响应带 `traceId`，不返回存储异常细节；凭证/签名错误仍返回 401。重试时生成新信封和 nonce，并保持原业务幂等键。出站回调准备阶段的可恢复存储故障使用已有的退避和重试次数预算，Consumer 禁用或永久配置错误不会因此自动重试。

`POST /api/webhook/trigger` 是独立业务入口，跳过管理员 JWT 过滤器，但必须通过 Consumer 加密认证；Bearer JWT 不能替代该认证。请求头为 `X-YiCore-Consumer-Code`，外层 JSON 为加密信封 `version`、`timestamp`、`nonce`、`encryptedKey`、`iv`、`bizData`、`sign`。版本为 `1.0`，时间戳为 Unix 毫秒，nonce 为 16 随机字节的 Base64URL 编码。使用登记的 `RSA_AES` 或 `SM2_SM4` 套件完成加密与签名，不能直接发送下面的解密后业务 JSON：

```json
{"chainName":"api-halt","params":{},"async":true,"callbackPath":"/callbacks/yicore","idempotencyKey":"order-001"}
```

业务字段 `chainName` 必填，`params`、`async` 和 `idempotencyKey` 可选；同步请求可省略 `callbackPath`，但 `async=true` 时必须提供有效的相对回调路径。幂等键最长 128 字符，符合 `[A-Za-z0-9][A-Za-z0-9._:-]{0,127}`，按 Consumer 隔离；nonce 防重放与业务幂等是两种机制。重试必须重新生成信封和 nonce。成功 Webhook 响应同样经加密，解密后读取 `R<YcBizExecuteResultVO>`；认证/格式错误响应为普通错误 JSON。

通过管理面登记 Consumer、公钥和密钥作用域。以下相对路径统一位于 `/api/engine/interaction-config`：`/consumers`（GET/POST）、`/consumers/{id}`（GET/PUT/DELETE）、`/consumers/{id}/enable`（PUT，query `enable`、`revision`）、`/keys/global`（GET）、`/keys/status`（GET）、`/keys/generate`、`/keys/import`（POST）、`/keys`（DELETE）。密钥状态参数为 `scopeType`、可选 `scopeRef`、`cryptoSuite`；删除另须 `expectedKeyVersion`。生成/导入可能返回私钥，响应禁止缓存；不要记录、公开或打包这些私钥。获取可用的加密客户端 Demo：`GET /api/engine/interaction-config/consumers/{id}/demo/{language}`，`language` 支持 `java`、`python`、`node`、`go`，返回 ZIP，私钥由调用者安全注入。

Consumer 创建时 `revision` 初始化为 0；修改请求正文和独立启停 query 必须携带最近读取的 `revision`。保存公钥、修改配置和启停均推进版本，陈旧版本返回 HTTP 409，缺少或非法版本返回 400。启停后重新读取详情再编辑，避免旧表单恢复旧公钥或启用状态。

`async=true` 返回的业务 `status=ACCEPTED` 表示持久化接收，不是执行成功；保存 `execId`、`traceId` 后查询进度。还应检查 `idempotentReplay` 和 `idempotencyBypassed`；后者为 `true` 时幂等保护未生效，可能重复执行。

异步受理与死信重排受全局及每 Consumer 的 QUEUED/RUNNING 配额限制，默认分别为 10000/1000；满载返回 HTTP 429，不创建新任务，已受理任务的幂等重放仍可返回。降低提交速率，等待消费后使用原业务幂等键、新 nonce 和新信封重试；参数见配置手册。

Consumer 创建/更新 JSON 为 `consumerCode`、`consumerName`、`cryptoSuite`、`callbackOrigin`、`consumerPublicKey`（均必填）和 `enable`（0/1，默认 1）；`consumerCode` 符合 `[A-Za-z0-9][A-Za-z0-9._-]{1,63}`。密钥生成/导入 JSON 为必填 `scopeType`（`GLOBAL`/`CONSUMER`）、`cryptoSuite`，以及 `scopeRef`、`publicKeyPem`、`privateKeyPem`；Consumer 作用域需对应调用方，导入需有效且匹配的密钥对。

| 方法与路径 | 用途与边界 |
| --- | --- |
| `GET /api/execution-jobs/{execId}` | JWT 管理面查询状态、attemptCount、maxAttempts、租约与错误；Consumer 凭证不能调用此接口 |
| `POST /api/execution-jobs/{execId}/cancel` | 取消仍在排队的任务，不保证中断已经执行的业务副作用 |
| `POST /api/execution-jobs/{execId}/requeue` | 重新入队死信任务，操作前核查副作用与重试条件 |
| `GET /api/callback-deliveries/by-execution/{execId}` | JWT 管理面查询独立的回调投递状态与失败信息 |
| `POST /api/callback-deliveries/{deliveryId}/redrive` | 重新排队死信回调，接收方必须处理重复投递 |

回调目标由具备管理权限的用户登记无路径 HTTPS `callbackOrigin`，业务请求仅能追加受限相对 `callbackPath`。执行状态与回调交付状态分别查询；回调失败不等于链未执行。管理入口使用统一的用户、多角色能力与租户资源授权，不能仅凭登录身份访问其他租户数据。出站请求仍受公网地址检查、HTTPS、禁用代理/重定向与请求限制约束，生产还需网关和基础设施出站策略。

### 幂等与密钥并发约束

`X-YiCore-Consumer-Code` 必须与登记的 `consumerCode` 大小写完全一致；数据库可匹配但大小写不同的别名返回认证失败，签名仍使用登记的请求编码。同一业务幂等键必须保持原 `async` 模式，跨同步/异步重用在相应去重记录仍有效时返回 HTTP 409（`CONCURRENT_MODIFICATION`），不会新执行业务。跨模式检查与占位/入队共用数据库受理锁，Redis 开关不改变该约束；重试仍须生成新信封和 nonce。

Consumer 专属密钥仅可为已存在、未删除的 Consumer 生成或导入，未知/已删除 scope 返回 404；禁用但未删除的 Consumer 仍可提前配置密钥。状态查询及生成/导入响应中的 `keyVersion` 是不透明字符串，每次替换都会更新，即使重新导入同一密钥材料也会变化。创建时省略 `expectedKeyVersion`，仅允许创建不存在的密钥；轮换/导入覆盖须在 JSON 中携带所见的 `expectedKeyVersion`，删除须在 query 中携带该字段。缺少覆盖前提、版本陈旧或并发创建冲突均返回 HTTP 409；刷新后确认当前密钥再操作，禁止自动拿最新版本重试旧删除意图。

