# YiCore Architecture

[Simplified Chinese](architecture.md) · **English**

YiCore is a rule and component orchestration platform. FlowDocument 2.0 is the authoring model; the server compiles it to strict IR 1.1 for immutable publishing, authoritative Registry snapshots, and deterministic execution. It does not include human approval or human-task models.

The server runs on Java 21, Spring Boot 4 / Spring Framework 7, and Jetty. HTTP APIs use Jackson 3, serialize identifiers as strings, and omit sensitive fields. Engine document and storage codecs use a separate Jackson 2 ObjectMapper, independent of HTTP message conversion.

## Module Boundaries

```text
yicore-api             Gateway HTTP RPC protocol, signatures and action annotations
yicore-gateway-client  Business application action hosting, registration and heartbeats
yicore-common          Web, security context, cache and Job SPI
yicore-runtime         IR validation, compilation, execution, context, and trace protocol
yicore-script-api      Script Host and Worker launch and transport contracts
yicore-script-host     Worker pools, timeouts, recycling, and isolation boundary
yicore-script-worker   Groovy and JavaScript worker process
yicore-engine          Authoring, versions, publishing, Registry, execution, and operations APIs
yicore-server          Spring Boot assembly entry point
yicore-job-xxl         Optional XXL-JOB adapter
yicore-action-archetype Business gateway action Maven Archetype
yicore-ui              Business flow and component canvases, data catalogs, and system administration
```

The primary dependency direction is `server -> engine -> runtime`. The Engine invokes workers through `script-host`. Workers depend only on `script-api` and never load Engine, Runtime, Server, or Spring application classes in reverse.

## Authoring and Publishing

The editor stores business flow documents. Server validation compiles them to IR 1.1 and immutable executable versions. Saving an unfinished draft does not change the published snapshot. Publishing performs these steps:

1. Decode and validate strict IR, variable contracts, limits, and node relations.
2. Pin exact component, script and data operation versions and build the complete reference closure. Capability fingerprints cover implementation artifacts, the runtime classpath and Java version, and the script Worker. After a build upgrade, restart and validate and publish components and flows in dependency order; see [release governance](visual-engine-governance.md).
3. Validate field types, control structures, permissions, budgets, and dependencies; run saved regression cases and record the compiled hash.
4. Update the published-version pointer and governance revision on the main record, create an immutable release package, and deploy it to development.
5. Refresh the in-process Registry snapshot after the transaction commits and publish a cluster reconciliation signal.

Test and production receive the same release package through development → test → production promotion. Publishing again does not directly change test or production deployments. Debugging uses development; consumers and scheduled jobs use their configured environment. Promotion and environment rollback verify the release package, target revision, and connection mappings. See [logical environments and promotion](visual-engine-governance.md#逻辑环境与晋级) (Chinese).

MySQL is the authoritative source for published state. Redis can hold cache data, shared login-protection budgets, synchronous Webhook idempotency state, and Registry reconciliation wake-ups. After receiving a reconciliation signal, a node filters stale messages by resource, code, and revision, then rebuilds its snapshot from the database.

## Execution and Traces

Debugging, business HTTP APIs, webhooks, asynchronous callbacks, local cron, and XXL-JOB all enter the same published-chain execution facade. The Runtime accepts only compiled strict IR and enforces timeouts, iteration counts, parallelism, recursion depth, node execution counts, and context size within the execution budget.

Each execution pins the chain version and compiled hash, creates a `traceId`, and records chain, node, attempt, branch, loop, script-process, and context-patch events in sequence order. Trace status is `COMPLETE`, `INCOMPLETE`, or `UNKNOWN`; missing events are never interpreted as proof of success.

## Script Boundary

The default `PROCESS` mode maintains separate worker pools for Groovy and JavaScript. The Host controls the command line, minimal environment, dedicated temporary directory, maximum heap, startup timeout, execution timeout, idle recycling, maximum execution count, and maximum lifetime.

`CONTAINER` is an extension mode that requires the application to provide a `WorkerLauncher` implementation. The container contract requires disabled networking, a read-only root filesystem, dropped capabilities, no-new-privileges, and limits for memory, CPU, PIDs, and tmpfs.

## Data Model

Flyway initializes an empty database with `V1__current_schema.sql`. See the [rule engine design](visual-rule-engine-design.md) for domain details. Main tables:

| Group | Tables | Purpose |
| --- | --- | --- |
| Identity and configuration | `yc_user` / `yc_role` / `yc_permission` / `yc_menu` / `yc_sys_config` | Users, roles, menus, permissions and configuration |
| Chains and scripts | `yc_chain` / `yc_chain_version` / `yc_script` / `yc_script_version` | Draft/published pointers and immutable versions |
| Execution and traces | `yc_exec_log` / `yc_exec_step` | Execution snapshots and ordered events |
| Interactions | `yc_interaction_consumer` / `yc_interaction_own_key` / `yc_interaction_nonce` | Encrypted interaction consumers, platform keys, and replay reservations |
| Async jobs and callbacks | `yc_execution_job` / `yc_callback_delivery` | Asynchronous execution jobs and callback delivery state |
| Archives | `yc_exec_log_archive` / `yc_exec_step_archive` / `yc_execution_job_archive` / `yc_callback_delivery_archive` | Partitioned archives of terminal executions, events, jobs, and callbacks |
| Business authoring | `yc_chain_draft` / `yc_flow_version` / `yc_flow_test_case` | Documents, compiled versions and regression cases |
| Components and data | `yc_component` / `yc_component_version` / `yc_connection` / `yc_data_operation` / `yc_data_operation_version` | Public contracts, private implementations and versioned operations |
| References | `yc_ref_index` | Exact dependency versions |
| Scheduling | `yc_job_trigger` | Scheduled trigger configuration |
| Environments and deployments | `yc_environment` / `yc_environment_connection` / `yc_flow_release_package` / `yc_flow_deployment` / `yc_flow_deployment_history` | Logical environments, connection mappings, release packages, and deployment history |

Chains and scripts each have two composite foreign keys. These constraints ensure that draft and published pointers can reference only an exact version owned by the same resource.

Variables, nodes, limits, and UI metadata remain inside versioned IR. YiCore does not split them into separate variable or template persistence models.

## API Boundaries

- Business APIs: `/api/engine/flows`, `/api/engine/business-components`, `/api/engine/connections`, `/api/engine/data-operations`
- Access management: `/api/system/**`
- Identity APIs: `/api/auth/**`
- Operations and execution APIs: `/api/engine/**`
- Async execution job management: `/api/execution-jobs/**` (administrator JWT)
- Callback delivery management: `/api/callback-deliveries/**` (administrator JWT)
- Webhooks: `/api/webhook/**`
- OpenAPI: `/v3/api-docs` and `/swagger-ui/**`

See [HTTP API](api_EN.md), [Configuration](configuration_EN.md), [IR Model](ir-model_EN.md), and [Security](security_EN.md) for the related contracts.
