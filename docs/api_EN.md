# YiCore HTTP API

[Simplified Chinese](api.md) · **English**

This guide describes the public contract of the current Controllers and DTOs. See [Quick Start](quickstart_EN.md) for deployment, [IR Model](ir-model_EN.md) for IR semantics, and [Security](security_EN.md) for security boundaries. Examples use Bash and `curl`. Every `YOUR_*` value is a placeholder: replace it with local credentials or actual response values, and never commit real credentials.

## Addresses and OpenAPI

The default local API address is `http://localhost:8714`. `YICORE_SWAGGER_ENABLED` defaults to `false` and controls both `springdoc.api-docs.enabled` and `springdoc.swagger-ui.enabled`. For local development, explicitly set it to `true`, restart, and visit:

- [Swagger UI](http://localhost:8714/swagger-ui/index.html)
- [OpenAPI JSON](http://localhost:8714/v3/api-docs)

Neither address passes through the `/api/*` JWT filter. Keep them disabled in production, or restrict access at the gateway when enabled.

## Authentication and Sessions

| Method and path | Request | Response and constraints |
| --- | --- | --- |
| `GET /api/auth/status` | Credentials are optional | `data.initialized`, `data.authenticated`; validates an existing Cookie/Bearer session; returns 503 when authentication storage is unavailable |
| `POST /api/auth/init` | `X-Bootstrap-Token` header; JSON `username`, `password` | Initializes the first administrator without signing in; returns 409 if initialized and 401 for an invalid bootstrap credential |
| `POST /api/auth/login` | JSON `username`, `password`; optional `deviceId`, `sessionId` | Defaults to `data.username` with JWT only in the HttpOnly Cookie; `?client=api` additionally returns `data.token` |
| `POST /api/auth/refresh` | Authenticated session | Renews the HttpOnly Cookie after confirming the session is unexpired, unrevoked, and belongs to an enabled account; the body does not return a JWT and `token_version` is unchanged |
| `POST /api/auth/logout` | Authenticated Cookie or Bearer | Advances the administrator's session version, revokes all existing JWTs for that administrator, and clears the Cookie |
| `GET /api/auth/me` | Authenticated session | Current user, tenant, roles, permissions, and visible menus |
| `POST /api/auth/password` | JSON `currentPassword`, `newPassword` | Changes the current user's password and revokes their existing sessions |

`username` is required and limited to 64 characters. `password` is required and limited to 72 UTF-8 bytes. New passwords for initialization, administrator creation/reset, and self-service changes require at least 12 characters and reject common passwords or passwords equal to the username. `deviceId` and `sessionId` are limited to 128 characters and only hint at login-protection scopes; they are not authentication factors.

Browsers use the `yicore_token` Cookie (`HttpOnly`, `SameSite=Strict`, `Path=/`) and should not read a JWT from the default login response or store it in localStorage. `Secure` depends on `yicore.security.cookie-secure` or HTTPS recognized by the server; production deployments must configure HTTPS and trusted proxies. Programmatic clients use `Authorization: Bearer <token>`, which takes precedence over the Cookie. A `client=api` login also sets the Cookie. Failure budgets, concurrency limits, or source request limits can return 429.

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

Set `API_TOKEN` to the login response's `data.token`. The Bootstrap Token is only for initialization and is not an API Bearer credential.

## Responses, Pagination, and Errors

Management APIs return `R<T>`:

```json
{"code":200,"msg":"操作成功","data":null,"traceId":null}
```

Check both the HTTP status and `code`. For execution, also check `data.success` and `data.executionStatus`: `code=200` does not mean a chain succeeded. Successful responses usually have an empty `traceId`. Errors from the global exception handler include a server-log correlation `traceId`; a 401 written directly by the JWT filter may omit it. This error correlation identifier and the execution identifier `data.traceId` serve different purposes. Neither provides authentication or idempotency.

| HTTP / `code` | Meaning and action |
| --- | --- |
| 400 | JSON, parameters, business document, compiled IR, or publishing validation violates the contract; correct the request before retrying |
| 401 | Missing, invalid, or revoked session; invalid bootstrap credential; or failed Webhook authentication |
| 404 | Chain, version, trace, or another resource not found |
| 409 | Administrator already initialized, or optimistic-version/draft-version/compiled-hash concurrency conflict; reload and validate rather than blindly overwriting |
| 413 / 429 | Request body exceeds its limit / request or login budget exceeded |
| 500 / 503 | Data-operation or internal failure / temporarily unavailable authentication service, Registry, or another service; retain the error correlation identifier |

Paginated `data` has `{"list":[],"total":0,"current":1,"size":10,"pages":0}`. `current` starts at 1 and defaults to 1; `size` defaults to 10 and is normalized to 1–100. Business flows use `GET /api/engine/flows?current=1` with optional keyword and 30 items per page. Preserve external long resource IDs as the decimal strings returned by the API to avoid JavaScript precision loss.

## Business flow authoring and publishing

`GET/POST /api/engine/flows` lists/creates business documents. `GET/PUT /{id}` reads/saves a draft using its revision. `POST /{id}/validate` returns success, diagnostics, version, and compiledHash; only a successfully validated version can be published. `POST /{id}/publish` requires revision, documentHash, version, and compiledHash.

`GET /{id}/published-contract` returns version, inputSchema, and outputSchema. `GET /{id}/versions` lists versions; `POST /{id}/versions/{version}/restore` creates a draft that must be revalidated. Preview and extraction use `POST /{id}/preview`, `POST /{id}/extraction/check`, and `POST /{id}/extraction`.

Flow regression cases use `GET/POST /{id}/test-cases`, `DELETE /{id}/test-cases/{caseId}?revision={revision}`, and `POST /{id}/test-cases/run` with the current revision and document hash. Business components are exposed under `/api/engine/business-components`, with separate public contract and private implementation permissions. Component version lifecycle state uses `GET /{id}/lifecycle` and `PUT /{id}/lifecycle/{version}`; changes require `expectedStatus`, `status`, and `reason`.

## Scripts

Script authoring uses immutable versions. Saving changes only the draft; validation and publication require the persisted `id`, `versionNo`, and `sourceHash`.

| API | Purpose |
| --- | --- |
| `GET /api/engine/script/list` | Query paginated scripts |
| `GET /api/engine/script/{id}` | Read the script and its draft and publication state |
| `POST /api/engine/script/authoring` | Create a script and its first draft version |
| `PUT /api/engine/script/authoring/{id}?optimisticVersion={version}` | Save a draft; `scriptCode` and `language` are immutable after creation |
| `POST /api/engine/script/{id}/validate` | Validate an exact draft version |
| `POST /api/engine/script/{id}/publish` | Publish the validated version |
| `PUT /api/engine/script/enable/{id}?enable=1` | Enable or disable a script; the query parameter `enable` must be `0` or `1` |
| `DELETE /api/engine/script/{ids}` | Delete up to 500 scripts using comma-separated IDs |

## Debugging and Traces

Management response envelopes use `msg`, without a `message` alias; `data.message` in debug results is a separate business field. Browser login and session identities use `username`.

`POST /api/engine/component/try-run` accepts only a JSON object for `cmpData`, never a JSON-encoded string. `conditionJudge` uses `cmpData.expression`, for example `{"logic":"RULE","leftPath":"$.input.age","operator":"GE","rightLiteral":18}`. Paths explicitly name `input` or `vars`; `${...}` and bare names are rejected. Missing variables never fall back to same-named inputs. Canvas conditions continue using the [JSON 2.0 condition protocol](visual-rule-json-protocol.md).

Trace detail always includes `graphs`, `stepTotal`, and `hasMore`. Unavailable graphs use an empty list; a final event page uses `false`. Missing fields cause a protocol error instead of inferred totals or a prematurely complete first page. Node input/output snapshots that were not captured appear as missing data.

Trace detail access requires `trace:read`; the server filters internal content by resource scope and `trace:internal:read`. `compiledHash` and `lastEventSequence` remain present but are `null` without internal read access. Clients do not invent values for these fields.

```bash
curl -sS -X POST "$API_BASE/api/engine/execute/debug" \
  -H "Authorization: Bearer $API_TOKEN" -H 'Content-Type: application/json' \
  --data '{"chainName":"api-halt","params":{},"traceId":"0123456789abcdef0123456789abcdef"}'
TRACE_ID=YOUR_EXECUTION_TRACE_ID
curl -sS "$API_BASE/api/engine/trace/$TRACE_ID" \
  -H "Authorization: Bearer $API_TOKEN"
```

Debugging executes a published chain. JSON `chainName` is required, and `params` is optional. Optional `traceId` must be 32 lowercase hexadecimal characters; generate a fresh value for each execution to query its trace after a timeout. It does not deduplicate execution. The response includes `traceId`, `chainCode`, `chainVersion`, `compiledHash`, `traceStatus`, `lastEventSequence`, `executionStatus`, `success`, `durationMs`, `message`, `data`, and `steps`. Execution failure may appear in the data of a successful HTTP response.

| Method and path | Query parameters |
| --- | --- |
| `GET /api/engine/trace/list` | `current`, `size`, `traceId`, `chainName`, `success` (1/0), `attentionType` (`ATTENTION`/`FAILED`/`SLOW`/`TRACE_ABNORMAL`), `sortMode` (`RECENT`/`RISK`), `operatorName`, `startTimeFrom`, `startTimeTo` |
| `GET /api/engine/trace/summary` | `traceId`, `chainName`, `operatorName`, `startTimeFrom`, `startTimeTo` |
| `GET /api/engine/trace/{traceId}` | Optional `afterStepOrder` for incremental step retrieval |

Time filters use ISO date-times. A network/proxy timeout means the outcome is unknown and execution may continue. Query its trace before running it again to avoid repeated side effects.

## Node Metrics

`GET /api/engine/metrics/node-top` returns node hotspots. `chainCode` identifies the owning chain, and `nodeId` identifies a node within that chain. Counts, failure rates, mean duration, and P95 use the same `(chainCode, nodeId)` grouping across versions. Identical node IDs in different chains produce separate rows. The `chainName` query still filters the root execution chain, so subchain nodes retain their own `chainCode`. Client row keys must combine the owning chain and node ID.

## Connections and data operations

`/api/engine/connections` manages independent connections and encrypted credentials. `/api/engine/data-operations` exposes operation contracts, versions and authorized authoring. Updates require revision; flows pin operation versions. MySQL single mode returns a complete row object, null for no rows, and rejects multiple rows.

## Webhooks, Async Execution, and Callback Index

If credential lookup or nonce storage is unavailable, inbound Webhooks return HTTP 503 with ordinary error JSON and a `traceId`, without storage error details. Invalid credentials/signatures still return 401. Retry with a new envelope and nonce while preserving the business idempotency key. Recoverable storage failures during outbound callback preparation use the existing backoff and attempt budget; disabled Consumers and permanent configuration errors remain non-retryable.

`POST /api/webhook/trigger` is a separate business entry point. It bypasses administrator JWT filtering but requires Consumer encrypted authentication; a Bearer JWT cannot replace it. The header is `X-YiCore-Consumer-Code`, and the outer JSON is an encrypted envelope containing `version`, `timestamp`, `nonce`, `encryptedKey`, `iv`, `bizData`, and `sign`. The version is `1.0`, the timestamp is Unix milliseconds, and the nonce encodes 16 random bytes as Base64URL. Encrypt and sign using the registered `RSA_AES` or `SM2_SM4` suite. Do not submit the following decrypted business JSON directly:

```json
{"chainName":"api-halt","params":{},"async":true,"callbackPath":"/callbacks/yicore","idempotencyKey":"order-001"}
```

`chainName` is required; `params`, `async`, and `idempotencyKey` are optional. Synchronous requests may omit `callbackPath`, but `async=true` requires a valid relative callback path. The idempotency key is limited to 128 characters and matches `[A-Za-z0-9][A-Za-z0-9._:-]{0,127}`, scoped by Consumer. Nonce replay protection and business idempotency are separate mechanisms. Generate a new envelope and nonce for a retry. Successful Webhook responses are also encrypted; decrypt them to read `R<YcBizExecuteResultVO>`. Authentication/format errors return ordinary error JSON.

Register Consumers, public keys, and key scopes on the management plane. The following relative paths all use `/api/engine/interaction-config` as their prefix: `/consumers` (GET/POST), `/consumers/{id}` (GET/PUT/DELETE), `/consumers/{id}/enable` (PUT, query `enable` and `revision`), `/keys/global` (GET), `/keys/status` (GET), `/keys/generate`, `/keys/import` (POST), `/keys` (DELETE). Key status parameters are `scopeType`, optional `scopeRef`, and `cryptoSuite`; deletion additionally requires `expectedKeyVersion`. Generation/import can return private keys and disables response caching; never log, publish, or package those keys. Download a working encrypted-client Demo with `GET /api/engine/interaction-config/consumers/{id}/demo/{language}`. Supported `language` values are `java`, `python`, `node`, and `go`; the response is a ZIP, and callers securely inject their private keys.

New Consumers receive `revision=0`. Update bodies and the separate enable query must carry the latest observed revision. Configuration saves, public-key replacement, and enabled-state changes advance it. Stale revisions return HTTP 409; missing or invalid revisions return 400. Reload detail after toggling state before editing again, so old forms cannot restore older keys or enabled states.

For `async=true`, business `status=ACCEPTED` means durable acceptance, not successful execution. Preserve `execId` and `traceId` for progress queries. Inspect `idempotentReplay` and `idempotencyBypassed`; `idempotencyBypassed=true` means deduplication was bypassed and execution may repeat.

Async admission and dead-letter requeue enforce global and per-Consumer QUEUED/RUNNING limits, defaulting to 10000/1000. Full capacity returns HTTP 429 without creating a new task; replay of an already accepted idempotent request remains available. Reduce submissions and retry after consumption with the original business idempotency key, a new nonce, and a new envelope. See the configuration reference for limits.

Consumer creation/update JSON contains required `consumerCode`, `consumerName`, `cryptoSuite`, `callbackOrigin`, `consumerPublicKey`, and optional `enable` (0/1, default 1). `consumerCode` matches `[A-Za-z0-9][A-Za-z0-9._-]{1,63}`. Key generation/import JSON contains required `scopeType` (`GLOBAL`/`CONSUMER`), `cryptoSuite`, and fields `scopeRef`, `publicKeyPem`, `privateKeyPem`. A Consumer scope must identify the caller; import requires a valid, matching key pair.

| Method and path | Purpose and boundary |
| --- | --- |
| `GET /api/execution-jobs/{execId}` | JWT management query for status, attemptCount, maxAttempts, lease, and errors; Consumer credentials do not grant access |
| `POST /api/execution-jobs/{execId}/cancel` | Cancels queued tasks; does not guarantee interruption of business side effects already executing |
| `POST /api/execution-jobs/{execId}/requeue` | Requeues dead-letter tasks; assess side effects and retry conditions first |
| `GET /api/callback-deliveries/by-execution/{execId}` | JWT management query for independent callback delivery status and failures |
| `POST /api/callback-deliveries/{deliveryId}/redrive` | Requeues dead-letter callbacks; receivers must handle duplicate delivery |

Users with the required management permission register a path-free HTTPS `callbackOrigin`. Business requests can append only a constrained relative `callbackPath`. Query execution and callback delivery separately; callback failure does not mean the chain was not executed. Management entries use the shared user, multi-role capability and tenant resource authorization model; authentication alone does not permit access to another tenant's data. Outbound requests enforce public-address checks, HTTPS, disabled proxies/redirects, and request limits; production also requires gateway and infrastructure egress policies.

### Idempotency and key mutation preconditions

`X-YiCore-Consumer-Code` must exactly match the registered `consumerCode`, including case. Aliases accepted by database collation are rejected during authentication; signatures use the registered wire value. Keep the original `async` mode when retrying a business idempotency key. Switching between synchronous and asynchronous modes returns HTTP 409 (`CONCURRENT_MODIFICATION`) while the relevant deduplication record is live, without starting new business work. Both reservation paths share a database admission mutex regardless of Redis configuration. Retries still need a new envelope and nonce.

Consumer-scoped keys require an existing, non-deleted Consumer; unknown/deleted scopes return 404. Disabled Consumers may still have keys configured. Key status and generation/import responses include an opaque string `keyVersion`, changed on every replacement, including re-importing identical key material. Omit `expectedKeyVersion` only when creating an absent key. Replacement generation/import must send the version observed by the operator in JSON; deletion must send it as a query parameter. Missing replacement preconditions, stale versions, and concurrent creation conflicts return HTTP 409. Refresh and reconfirm before retrying; never automatically replay stale deletion intent with a freshly fetched version.

