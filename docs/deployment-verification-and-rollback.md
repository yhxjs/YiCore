# YiCore 部署验签与回滚

**简体中文** · [English](deployment-verification-and-rollback_EN.md)

本手册适用于 [yhxjs/YiCore](https://github.com/yhxjs/YiCore) 的 `.github/workflows/release.yml` 产出的 Server 与 UI 镜像。工作流生成 `ghcr.io/yhxjs/yicore-server` 与 `ghcr.io/yhxjs/yicore-ui`。源码发布不代表镜像已发布；部署前须确认 Release 工作流成功，并从工作流输出取得实际镜像摘要。

生产部署只能使用不可变摘要引用，例如 `ghcr.io/yhxjs/yicore-server@sha256:<64 位十六进制摘要>`，不得按可变 tag 部署。

## 发布前运行门禁

CI 与发布的 Java 21 主 reactor 必须执行 `clean verify`，并由 `scripts/verify-worker-failsafe-report.mjs` 确认 Worker 的 `ShadedJarNoticeIT` Failsafe 报告存在、执行数大于零且 failures/errors/skipped 均为零。仅执行 `package` 不满足发布校验。

发布工作流先构建、扫描、证明与签名 staging 镜像，将同一不可变摘要保存到 `release-image-server` / `release-image-ui` artifact。随后 `image-smoke` 在 `ubuntu-24.04`（amd64）与 `ubuntu-24.04-arm`（arm64）原生 Docker runner 上，按 server artifact 中的同一多架构摘要分别拉取平台镜像；不接受以 QEMU 模拟另一架构。脚本核对拉取的平台与实际运行容器的镜像身份，使用临时 MySQL，检查 readiness 为 `UP`，初始化管理员，并为 Groovy 与 JavaScript 分别发布“流程 → 固定版本组件 → 固定版本脚本”。通过 Server 调试执行接口传入 6 和 7，核对脚本计算结果为 42；还会发布返回 -1 的新脚本版本，验证既有引用仍使用固定版本。该门禁覆盖 Server 的发布注册表、Runtime、Script Host 及最终 GraalVM 镜像内的 Worker。

任一架构、readiness、脚本校验或执行失败都会阻止独立的 `promote` job；只有全部通过才会提升 Server/UI 稳定标签，然后创建 GitHub Release。若原生 arm64 runner 不可用，发布保持失败或等待，不能删掉该门禁后继续发布。凭证运行时随机生成，以权限受限的临时 env 文件传给容器，不输出凭证或原始 Docker 诊断；`finally` 与工作流 `always()` 清理步骤负责删除容器、网络及凭证文件。

需要手工重现时，在与目标架构相同的 Linux Docker 主机上，下载本次工作流的 `release-image-server` artifact 并解压到 `staging/`，使用 Node 20.19 或更高版本执行：

```bash
export YICORE_SMOKE_PLATFORM=linux/amd64 # arm64 主机使用 linux/arm64
export YICORE_SMOKE_PREFIX="yicore-smoke-manual-$(openssl rand -hex 6)"
trap 'node scripts/smoke-final-image.mjs --cleanup' EXIT
node scripts/smoke-final-image.mjs staging/release-image.json
```

`node --test scripts/*.test.mjs` 验证门禁逻辑与失败分支；其中 Docker 边界使用替身，这些测试通过不等于真实镜像冒烟通过。发布是否满足运行门禁，以本次工作流两个原生 `image-smoke` job 对相同摘要的成功记录为准。

## 标签提升失败后的恢复

`promote` 在写稳定标签前比较完整 SemVer 标签与本次已通过运行门禁的 `DIGEST`。标签不存在时允许提升；已存在且摘要相同允许重跑，以恢复服务端已接受标签、客户端却丢失响应或后续标签失败的情况。不同摘要、无法读取唯一顶层摘要、鉴权失败和网络故障均拒绝提升，不能删除版本标签来绕过校验。重跑失败的 `promote` job 时必须保留同一次运行的 `release-image-*` artifact；随后会按其同一摘要重新应用全部可变别名并继续发布。不可将其他构建的 descriptor 混入重试。

本地 `node --test scripts/verify-release-tag.test.mjs` 用进程边界替身覆盖部分成功重试、不同摘要拒绝和查询失败；真实 GHCR 的部分写入故障仍需在隔离仓库演练。

## 前置条件

- 安装 Docker Compose v2、Cosign、GitHub CLI、`curl` 与 `sha256sum`。
- `docker login ghcr.io` 已具备拉取镜像权限，`gh auth status` 已通过。
- 当前目录包含生产使用的 `docker-compose.yml` 与已审核的 `.env`。
- 变更单记录发布版本、审批人、维护窗口和数据库备份位置。

设置本次发布输入；摘要从 Release 工作流的 `images` job 或 GHCR 中取得，不要手工推测：

```bash
export SERVER_IMAGE='ghcr.io/yhxjs/yicore-server'
export SERVER_DIGEST='sha256:<server digest>'
export UI_IMAGE='ghcr.io/yhxjs/yicore-ui'
export UI_DIGEST='sha256:<ui digest>'
export DEPLOY_RECORD="$(mktemp -d ./deploy-record-XXXXXX)"
```

## 部署前记录与备份

先记录当前运行版本的上一版本镜像摘要；没有这两个记录不得开始部署：

```bash
SERVER_CONTAINER="$(docker compose ps -q yicore-server)"
UI_CONTAINER="$(docker compose ps -q yicore-ui)"
test -n "${SERVER_CONTAINER}" && test -n "${UI_CONTAINER}"
docker inspect --format '{{.Config.Image}}' "${SERVER_CONTAINER}" > "${DEPLOY_RECORD}/server.previous-image"
docker inspect --format '{{.Config.Image}}' "${UI_CONTAINER}" > "${DEPLOY_RECORD}/ui.previous-image"
grep -Eq '@sha256:[0-9a-f]{64}$' "${DEPLOY_RECORD}/server.previous-image"
grep -Eq '@sha256:[0-9a-f]{64}$' "${DEPLOY_RECORD}/ui.previous-image"
```

创建部署前数据库备份，同时保存 Flyway 状态和校验和：

```bash
docker compose exec -T mysql sh -c \
  'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysqldump --single-transaction --routines --triggers -uroot yicore' \
  > "${DEPLOY_RECORD}/yicore.sql"
docker compose exec -T mysql sh -c \
  'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot --batch --raw yicore -e "SELECT installed_rank,version,description,checksum,success FROM flyway_schema_history ORDER BY installed_rank"' \
  > "${DEPLOY_RECORD}/flyway-before.tsv"
sha256sum "${DEPLOY_RECORD}/yicore.sql" > "${DEPLOY_RECORD}/yicore.sql.sha256"
test -s "${DEPLOY_RECORD}/yicore.sql"
```

将整个 `${DEPLOY_RECORD}` 目录复制到部署主机之外的受控备份存储，并验证能够读取。

## 验证签名与证明

以下函数将证书签发者限制为 GitHub Actions OIDC，并将证书身份限制为 `yicore/yicore` 仓库的 `release.yml` 工作流。它还分别验证 GitHub 构建来源证明和 SPDX SBOM 证明：

```bash
verify_image() {
  IMAGE="$1"
  DIGEST="$2"
  printf '%s\n' "${DIGEST}" | grep -Eq '^sha256:[0-9a-f]{64}$' || return 1

  cosign verify \
    --certificate-oidc-issuer 'https://token.actions.githubusercontent.com' \
    --certificate-identity-regexp '^https://github\.com/yicore/yicore/\.github/workflows/release\.yml@refs/(heads/main|tags/v[0-9]+\.[0-9]+\.[0-9]+.*)$' \
    "${IMAGE}@${DIGEST}" || return

  gh attestation verify "oci://${IMAGE}@${DIGEST}" \
    --repo yicore/yicore \
    --signer-workflow yicore/yicore/.github/workflows/release.yml \
    --predicate-type https://slsa.dev/provenance/v1 || return

  gh attestation verify "oci://${IMAGE}@${DIGEST}" \
    --repo yicore/yicore \
    --signer-workflow yicore/yicore/.github/workflows/release.yml \
    --predicate-type https://spdx.dev/Document/v2.3 || return
}

verify_image "${SERVER_IMAGE}" "${SERVER_DIGEST}" || exit 1
verify_image "${UI_IMAGE}" "${UI_DIGEST}" || exit 1
```

任一命令失败都必须停止部署，不能以 tag 拉取或跳过验证继续。

## 部署与健康验证

用已验证的摘要生成本次部署覆盖文件，并检查 Compose 最终解析出的镜像：

```bash
cat > "${DEPLOY_RECORD}/images.override.yml" <<EOF
services:
  yicore-server:
    image: ${SERVER_IMAGE}@${SERVER_DIGEST}
  yicore-ui:
    image: ${UI_IMAGE}@${UI_DIGEST}
EOF

docker compose -f docker-compose.yml -f "${DEPLOY_RECORD}/images.override.yml" config --images
docker compose -f docker-compose.yml -f "${DEPLOY_RECORD}/images.override.yml" pull yicore-server yicore-ui
docker compose -f docker-compose.yml -f "${DEPLOY_RECORD}/images.override.yml" up -d --no-build --wait yicore-server yicore-ui
```

验证运行引用、容器健康和外部入口；端口如有覆盖，应相应替换：

```bash
test "$(docker inspect --format '{{.Config.Image}}' "$(docker compose ps -q yicore-server)")" = "${SERVER_IMAGE}@${SERVER_DIGEST}"
test "$(docker inspect --format '{{.Config.Image}}' "$(docker compose ps -q yicore-ui)")" = "${UI_IMAGE}@${UI_DIGEST}"
curl --fail --silent --show-error http://127.0.0.1:8714/actuator/health/readiness
curl --fail --silent --show-error http://127.0.0.1:8521/ > /dev/null
docker compose ps
```

构建升级会改变发布清单中的制品身份（含依赖、Java 版本和 Worker），旧清单将拒绝执行。切换前停止新任务受理并排空在途任务；在新进程中从底层组件开始，更新精确依赖版本、重新校验并发布，最后发布引用它们的流程。不要原地改写旧发布记录，也不要让不同构建同时接收同一批发布版本的流量。详见[发布治理](visual-engine-governance.md)。

随后执行一次登录、读取业务流程列表和一条无副作用的已发布流程冒烟测试，并在观测平台确认错误率、延迟、数据库连接和 Worker 指标无回归。

## 执行终态 journal 的持久性验收

journal 目录须由单个 Server 实例独占，不得由多个进程同时写入或在运行中人工搬动文件。准入使用启动时重建的计数，成功写入/删除/隔离更新计数；回放时对账外部变化，避免每次业务准入枚举目录。

Linux 等支持目录 `FileChannel.force(true)` 的平台按“临时文件 force → 原子改名 → 父目录 force”确认保存；创建目录时同步其父目录，删除同步原目录，隔离同步源与目标目录。同步错误会使保存/清理失败或触发隔离错误日志，不应作为成功恢复凭据。底层持久卷仍须提供相应 fsync/rename 契约。

Windows 的 Java 文件提供者不支持相同目录同步，本实现明确记录警告，仅承诺进程重启恢复，不承诺宿主掉电安全。需要掉电恢复保证的部署须使用受支持的 Linux 持久卷；网络文件系统与容器卷必须独立验收。上线前在隔离 VM/卷上，在 file force、rename、directory force 前后注入崩溃，重启核对所有已确认保存的 trace；单测、正常进程重启及 WSL 文件操作不能替代真实断电验证。

## 应用回滚

以下命令适用于相同数据库 Schema 的构建之间切换 Server/UI 镜像；Schema 不同时，必须同时恢复与应用版本匹配的数据库备份，不能只切换镜像。

```bash
export PREVIOUS_SERVER_REF="$(cat "${DEPLOY_RECORD}/server.previous-image")"
export PREVIOUS_UI_REF="$(cat "${DEPLOY_RECORD}/ui.previous-image")"
grep -Eq '@sha256:[0-9a-f]{64}$' <<< "${PREVIOUS_SERVER_REF}" || exit 1
grep -Eq '@sha256:[0-9a-f]{64}$' <<< "${PREVIOUS_UI_REF}" || exit 1

verify_image "${PREVIOUS_SERVER_REF%@*}" "${PREVIOUS_SERVER_REF##*@}" || exit 1
verify_image "${PREVIOUS_UI_REF%@*}" "${PREVIOUS_UI_REF##*@}" || exit 1

cat > "${DEPLOY_RECORD}/rollback.override.yml" <<EOF
services:
  yicore-server:
    image: ${PREVIOUS_SERVER_REF}
  yicore-ui:
    image: ${PREVIOUS_UI_REF}
EOF

docker compose -f docker-compose.yml -f "${DEPLOY_RECORD}/rollback.override.yml" pull yicore-server yicore-ui
docker compose -f docker-compose.yml -f "${DEPLOY_RECORD}/rollback.override.yml" up -d --no-build --wait yicore-server yicore-ui
curl --fail --silent --show-error http://127.0.0.1:8714/actuator/health/readiness
curl --fail --silent --show-error http://127.0.0.1:8521/ > /dev/null
```

回滚后先确认发布版本清单与回滚构建匹配；若版本已在新构建重新发布，须在回滚构建中按组件依赖顺序重新校验、发布，再恢复受理。仅镜像 readiness 成功不能证明流程可执行。重复业务冒烟测试并记录原因、影响时段和实际运行摘要。

## 数据库备份恢复

数据库备份恢复是独立的破坏性操作，仅在应用回滚不足且已确认需要回退数据时执行。它会丢失备份时间点之后的写入，必须先停止入口流量、取得单独审批，并再备份当前故障现场。恢复命令如下：

```bash
sha256sum --check "${DEPLOY_RECORD}/yicore.sql.sha256"
docker compose stop yicore-server
docker compose exec -T mysql sh -c \
  'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; mysql -uroot -e "DROP DATABASE IF EXISTS yicore; CREATE DATABASE yicore CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"'
docker compose exec -T mysql sh -c \
  'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot yicore' \
  < "${DEPLOY_RECORD}/yicore.sql"
docker compose -f docker-compose.yml -f "${DEPLOY_RECORD}/rollback.override.yml" up -d --no-build --wait yicore-server yicore-ui
```

不得修改、删除或重写任何已经发布或执行的 Flyway 迁移文件，也不得手工改写 `flyway_schema_history`。数据库恢复必须使用同一备份中的业务表和 Flyway 历史，恢复后再运行健康检查、数据一致性检查和业务冒烟测试。
