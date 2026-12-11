# YiCore Security Guide

[Simplified Chinese](security.md) · **English**

Report security vulnerabilities only through a private channel confirmed directly by the maintainers, as described in the root [Security Policy](../SECURITY.md). The official channel is not yet determined, so the bundled proxy returns HTTP 404 for `/.well-known/security.txt`. Maintainers must update the policy and proxy response together after verifying the private reporting flow. Do not disclose exploitable details in a public issue, discussion, or pull request.

## Identity and Credentials

YiCore provides first-administrator initialization, BCrypt password storage, JWT authentication, and user/multiple-role authorization. Users are stored in `yc_user`; created resources reference stable owner IDs. Production deployments must:

- Use a sufficiently long random value for `yicore.security.jwt-secret`.
- Use a dedicated database account with a strong password.
- Set `yicore.security.allow-reset-admin=false`.
- Enable HTTPS, request-size limits, rate limits, and access auditing at a reverse proxy or gateway.
- Treat webhooks as a separate exposure surface, restrict sources at the gateway, and manage caller credentials.

First initialization requires `X-Bootstrap-Token` matching `yicore.security.bootstrap-token`. Browser login creates a session through the HttpOnly, SameSite=Strict `yicore_token` Cookie. Programmatic clients obtain a response Bearer token only with `POST /api/auth/login?client=api`. Logout revokes all existing sessions for that administrator. See [HTTP API](api_EN.md) for the calling contract.

### Progressive Login Protection

Administrator password failures use a fixed 15-minute window. When an address, valid device ID, or valid session ID reaches five failures for one account, only that scope is blocked. Browser-generated device ID and session ID values can be cleared or forged; they are not authentication factors, cannot replace a password or JWT, and must never authorize a request or relax the address budget.

Aggregate account risk classifies distributed failures as normal, elevated, or high for logs, metrics, and alerts. Independently, `yicore.security.login-protection.account-lock-failures` (default 100 failures in the fixed window) temporarily blocks new logins for the account from every address, including correct passwords before BCrypt verification. This counters distributed guessing but lets an attacker who knows the account name deny new logins. Mitigate the attack sources before following [Login Protection and Unlocks](observability_EN.md#login-protection-and-unlocks). The default window is 15 minutes; expiry or an explicit unlock restores access. Existing JWTs remain valid. Metric tags are bounded enums, and generated audit fields contain SHA-256 references rather than usernames, addresses, or other raw identifiers. Unlock reasons must contain only a ticket or incident identifier, never credentials or raw subject details.

## Permission Model and Execution Authorization

JWT `userId` and `tokenVersion` claims must be positive integers; strings and fractional numbers are rejected. JWT does not trust client permission claims. Each protected request checks user status, session version, and effective role permissions against the database. Permissions are the union of active roles, with default denial when a capability is absent. Revoking a role takes effect without waiting for JWT or cache expiry. New users and users with reset passwords must change their password first; password changes invalidate earlier sessions.

Menus bind registered permission codes to an allowed set of frontend pages; hiding a menu never replaces API authorization. An operation requires both its capability and resource ownership/role grants. Ownership alone does not grant publication, execution, or grant-management capabilities. Saving, validation, publication, and reference selection check dependency access. Lists, traces, and metrics apply scope before pagination or aggregation. User, role, menu, and resource-grant changes include revision checks, last-effective-super-administrator protection, and audit records.

Generating, importing, rotating or deleting an interaction key writes to `yc_audit_log` in the same transaction; audit failures roll back the key mutation. Records contain the actor, resource tenant, scope, crypto suite, and previous/new versions and public-key fingerprints, without private keys or full PEM material. Deleting a consumer also preserves key-deletion records. Global keys belong to the platform tenant; dedicated keys belong to the consumer's tenant, regardless of the administrator's current tenant.

See [User and Permission Management](user-access-management.md). Component use and implementation access are independent permissions; public catalog and private management endpoints are separate. Traces, debugging, and metrics also check component implementation scope. Webhook consumers have flow allowlists, jobs bind an identity, and asynchronous execution rechecks authorization and the accepted version; see [Publication and Execution Identity](visual-engine-governance.md).

Runtime authorization follows "publish to authorize": execution runs against the immutable snapshot captured at publish time and does not re-adjudicate node permissions by caller identity. Caller authentication belongs to the entry surface — JWT on the management plane, and Consumer credentials with encrypted envelopes on the business webhook plane.

Execution admission still checks the current tenant ownership of dependencies, including the existence, enabled state, and tenant ownership of gateways. Moving a published flow or component across tenants does not transfer permission to use its original gateway credentials.

## Script Execution

The default `PROCESS` mode runs Groovy and JavaScript in separate JVM workers. It limits maximum heap, environment variables, working directories, protocol frames, diagnostic output, execution time, and worker lifetime. This isolates the Server process but is not a complete operating-system security boundary.

Only trusted administrators should be allowed to publish scripts. High-risk deployments should provide a `WorkerLauncher` for `CONTAINER` mode and enforce disabled networking, a read-only root filesystem, dropped capabilities, no-new-privileges, and limits for memory, CPU, PIDs, and tmpfs. Include the Worker image and script dependencies in supply-chain scanning.

Groovy casts, typed declarations, closure parameters, and loop variables accept value types only: primitives, strings, numbers, collection interfaces, and arrays of those types. They cannot construct file or other host-capability objects through coercion. Subscripts accept numeric constants or permitted constant string keys only; use Map/List `get(key)` for dynamic data keys. Explicit `getAt`/`putAt` calls are unavailable. Metaprogramming entry points including `respondsTo`, `doMethodInvoke`, `hasProperty`, `getMetaMethod`, and `getStaticMetaMethod` are prohibited to prevent discovering or invoking blocked methods by string name. Method, property, subscript, and type checks provide defense in depth; a method-name denylist cannot guarantee coverage of every dynamic dispatch path and does not replace trusted authors or operating-system isolation.

SQL data operations use explicitly configured, separate business connections and accept restricted SELECT/read-only CTEs. Named locks, sleep/benchmark functions, file reads, LAST_INSERT_ID with arguments, user-variable assignments, and SQL comments are conservatively rejected. Dangerous patterns inside literals may also be rejected; bind business data as parameters. `${name}` accepts only simple parameter names and becomes a JDBC prepared-statement parameter; values are never evaluated as SQL or OGNL. Connection accounts should have only read access to the target business database. SELECT classification and JDBC readOnly do not replace database permissions.

## Callbacks and Outbound Requests

User-controlled HTTP data sources and encrypted callbacks in Engine all pass through one outbound transport boundary. HTTP data sources allow only HTTP(S) on the default ports (80/443); encrypted callbacks allow only HTTPS on ports 1-65535. Each request resolves its target host once; a request is rejected if any resolved address is non-public, and the socket may connect only to the address set validated for that request. The original hostname remains in the URL so HTTPS still performs the corresponding SNI and certificate-hostname checks. Proxies and redirects are disabled, while connection, whole-request, and response-body limits are enforced centrally.

Encrypted callback targets use a path-free HTTPS `callbackOrigin` registered by an administrator with Consumer-management permission; a caller may append only a constrained relative `callbackPath`. The application has no separate callback-host allowlist property. These application controls provide defense in depth, but they do not replace production permission controls or infrastructure egress ACLs.

## Redis and Clusters

Redis can hold cache data, Registry reconciliation signals, shared login-protection budgets, and synchronous Webhook idempotency state when Redis is enabled; MySQL remains authoritative for published data. When Redis is disabled, synchronous Webhook idempotency moves to MySQL, while login-protection windows and unlock generations are local to one JVM. Production Redis instances should use ACLs, passwords, network isolation, and transport encryption. Multi-instance deployments should enable shared Redis and Registry reconciliation so instances share login budgets, observe unlocks immediately, and synchronize published state.

## Data and Logs

- Keep execution input, output, context, errors, and callback responses bounded and redacted.
- API errors must not expose script source, host paths, process arguments, internal class names, or stack traces.
- Backups and restores must cover every `yc_*` table, and the restore procedure must be tested regularly.
- Trace and metric retention must comply with organizational data-minimization and privacy requirements.

## Dependencies and Releases

Use lockfiles and pinned Maven and npm coordinates. Review dependency updates, licenses, and CVEs. Before a release, run the complete Java, frontend, and repository-independence test suites and retain reproducible build records. Production deployments must follow [Deployment Verification and Rollback](deployment-verification-and-rollback_EN.md) to verify image digests, GitHub OIDC signatures, and build/SBOM attestations.

### Dependency security boundaries

- **GHSA-crwc-vw2r-qr6m / OGNL:** Scanners report the OGNL 3.4.4 embedded in MyBatis 3.5.19. The [upstream advisory](https://github.com/advisories/GHSA-crwc-vw2r-qr6m) requires untrusted expressions, permissive MemberAccess, and reliance on the invocation block list as a sandbox. Current MyBatis mapper expressions are defined in application code; user SQL uses separate JDBC parameter binding, with no public OGNL evaluation entry point. Reassess this conclusion before adding dynamic mappers or expression features. Dependency updates must use a MyBatis version supported by MyBatis-Plus and pass full application startup validation.
- **GHSA-f8vw-8vgh-22r9 / XXL-JOB:** The [advisory](https://github.com/advisories/GHSA-f8vw-8vgh-22r9) concerns arbitrary HTTP requests in the example `SampleXxlJob.httpJobHandler`. Current artifacts contain only `xxl-job-core` and YiCore's execution adapter, without that example handler. Reassess when adding scheduler handlers or packaging the example project.

These are applicability assessments of current call paths and artifacts, not claims that the libraries are patched. Retain scan results without global ignore rules. Release gates continue to reject High/Critical findings.

Before publication, run `node scripts/verify-no-local-secrets.mjs` from the repository root to inspect `.env` and candidate publication files for credential assignments, known token prefixes, private-key PEM/containers, and credential-bearing URIs. The scanner covers implemented heuristics, does not scan Git history, and cannot prove the absence of secrets; manually review release manifests and archives as well. Keep `.tmp`, `dist-*`, `test-results-*`, local process files, runtime data, and private keys outside release artifacts and Docker build contexts. Existing local data and private keys need not be deleted; retain them in controlled local storage or a secret store, and publish only empty/placeholder templates. Follow the [Secret Rotation Runbook](secret-rotation-runbook.md) after exposure.
