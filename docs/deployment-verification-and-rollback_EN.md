# YiCore Deployment Verification and Rollback

[Simplified Chinese](deployment-verification-and-rollback.md) · **English**

This runbook covers the Server and UI images produced by `.github/workflows/release.yml` in [yhxjs/YiCore](https://github.com/yhxjs/YiCore). The workflow produces `ghcr.io/yhxjs/yicore-server` and `ghcr.io/yhxjs/yicore-ui`. Publishing source does not publish images; confirm a successful release workflow and obtain the actual image digests from its outputs before deployment.

Production deployments must use immutable digest references such as `ghcr.io/yhxjs/yicore-server@sha256:<64-hex digest>`, never mutable tags.

## Pre-release runtime gates

The Java 21 CI and release reactors run `clean verify`. `scripts/verify-worker-failsafe-report.mjs` requires the Worker's `ShadedJarNoticeIT` Failsafe report to exist, contain executed tests, and have zero failures, errors and skips. `package` alone is insufficient.

The release workflow builds, scans, attests and signs staging images, then records their immutable digests in the `release-image-server` and `release-image-ui` artifacts. The `image-smoke` matrix pulls the same server index digest on native `ubuntu-24.04` (amd64) and `ubuntu-24.04-arm` (arm64) Docker runners. It rejects foreign architectures instead of using QEMU, verifies the pulled platform and running container image identity, starts a temporary MySQL instance, requires readiness `UP`, and initializes an administrator. For each of Groovy and JavaScript it publishes a flow referencing a fixed component version, whose rules reference a fixed script version. The Server debug execution API receives inputs 6 and 7 and must return the script's computed result of 42. A newer script version returning -1 is also published, proving existing references retain their pinned version. This exercises the Server's published registry, Runtime, Script Host, and bundled Worker in the final GraalVM image.

The separate `promote` job waits for both architectures before publishing any Server/UI stable tags; the GitHub Release waits for promotion. An unavailable native runner blocks release. Random credentials use private temporary env files, never command arguments or diagnostic output. Script `finally` and workflow `always()` cleanup remove containers, network and credential files.

To reproduce on a native Linux Docker host with Node 20.19 or newer, extract this run's `release-image-server` artifact into `staging/` and run:

```bash
export YICORE_SMOKE_PLATFORM=linux/amd64 # use linux/arm64 on an arm64 host
export YICORE_SMOKE_PREFIX="yicore-smoke-manual-$(openssl rand -hex 6)"
trap 'node scripts/smoke-final-image.mjs --cleanup' EXIT
node scripts/smoke-final-image.mjs staging/release-image.json
```

`node --test scripts/*.test.mjs` checks gate behavior using a Docker boundary stub. Passing these tests does not prove that a real image ran successfully; use the two native `image-smoke` jobs for the exact release digest as runtime evidence.

## Recovering failed tag promotion

Before updating stable tags, `promote` compares the full SemVer tag with the `DIGEST` that passed the runtime gates. An absent tag allows promotion; an existing tag at the same digest allows a retry after the registry accepted a tag but the client lost the response or a later tag failed. A different digest, an unreadable top-level digest, authentication failures, and transport failures stop promotion. Never delete an immutable version tag to bypass this check. Retry the failed `promote` job with the same run's `release-image-*` artifact; it reapplies all mutable aliases at that verified digest before publication continues. Do not substitute a descriptor from another build.

`node --test scripts/verify-release-tag.test.mjs` covers partial-success retries, digest conflicts, and inspection failures with a process-boundary substitute. Actual GHCR partial-write faults still require an isolated-registry drill.

## Prerequisites

- Install Docker Compose v2, Cosign, GitHub CLI, `curl`, and `sha256sum`.
- Confirm `docker login ghcr.io` can pull the images and `gh auth status` succeeds.
- Run from the directory containing the approved production `docker-compose.yml` and `.env`.
- Record the release, approver, maintenance window, and database-backup destination in the change ticket.

Set the release inputs from the Release workflow `images` job or GHCR; never guess a digest:

```bash
export SERVER_IMAGE='ghcr.io/yhxjs/yicore-server'
export SERVER_DIGEST='sha256:<server digest>'
export UI_IMAGE='ghcr.io/yhxjs/yicore-ui'
export UI_DIGEST='sha256:<ui digest>'
export DEPLOY_RECORD="$(mktemp -d ./deploy-record-XXXXXX)"
```

## Pre-deployment Capture and Backup

Record the previous image digest for both running services. Do not deploy without these rollback records:

```bash
SERVER_CONTAINER="$(docker compose ps -q yicore-server)"
UI_CONTAINER="$(docker compose ps -q yicore-ui)"
test -n "${SERVER_CONTAINER}" && test -n "${UI_CONTAINER}"
docker inspect --format '{{.Config.Image}}' "${SERVER_CONTAINER}" > "${DEPLOY_RECORD}/server.previous-image"
docker inspect --format '{{.Config.Image}}' "${UI_CONTAINER}" > "${DEPLOY_RECORD}/ui.previous-image"
grep -Eq '@sha256:[0-9a-f]{64}$' "${DEPLOY_RECORD}/server.previous-image"
grep -Eq '@sha256:[0-9a-f]{64}$' "${DEPLOY_RECORD}/ui.previous-image"
```

Create the database backup and capture the Flyway state before deployment:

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

Copy the complete `${DEPLOY_RECORD}` directory to controlled storage outside the deployment host and verify that it is readable.

## Verify Signatures and Attestations

This function restricts the certificate issuer to GitHub Actions OIDC and the identity to this repository's `release.yml` workflow. It also verifies the GitHub build-provenance and SPDX SBOM attestations:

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

Stop the deployment if any command fails. Do not substitute a tag or bypass verification.

## Deploy and Verify Health

Create a deployment override from the verified digests and inspect the resolved Compose image list:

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

Verify the running references, container health, and external endpoints. Adjust ports when the deployment overrides them:

```bash
test "$(docker inspect --format '{{.Config.Image}}' "$(docker compose ps -q yicore-server)")" = "${SERVER_IMAGE}@${SERVER_DIGEST}"
test "$(docker inspect --format '{{.Config.Image}}' "$(docker compose ps -q yicore-ui)")" = "${UI_IMAGE}@${UI_DIGEST}"
curl --fail --silent --show-error http://127.0.0.1:8714/actuator/health/readiness
curl --fail --silent --show-error http://127.0.0.1:8521/ > /dev/null
docker compose ps
```

A build upgrade changes the artifact identity recorded in release manifests, including dependencies, the Java version, and the Worker. Old manifests reject execution. Stop admission and drain in-flight work before switching. In the new process, start with leaf components, update exact dependency versions, validate and publish, and finally publish the flows that reference them. Do not rewrite immutable release records or serve the same release versions from mixed builds. See [release governance](visual-engine-governance.md).

Then sign in, read the business-flow list, execute one side-effect-free published-flow smoke test, and check error rate, latency, database connections, and Worker metrics.

## Finalization Journal Durability Acceptance

Each journal directory must have one Server writer. Do not share it between processes or manually move files while running. Admission reads a startup-rebuilt count; successful writes, deletes, and quarantine moves update it, and recovery reconciles external changes.

On Linux and other providers supporting directory `FileChannel.force(true)`, saving follows temporary-file force, atomic rename, then parent-directory force. New directories sync their parents; deletion syncs the source directory; quarantine syncs both directories. Sync errors fail save/cleanup or emit quarantine errors. The underlying durable volume must honor fsync and rename.

Windows Java providers do not offer the same directory sync; startup logs this limitation and supports process-restart recovery only, not host power-loss durability. Deployments requiring power-loss recovery must use a supported Linux durable volume and validate network/container filesystems separately. In an isolated VM/volume, inject crashes around file force, rename, and directory force and reconcile every acknowledged trace after reboot. Unit tests, orderly process restarts, and WSL file operations do not prove power-loss safety.

## Application Rollback

The commands below switch Server/UI images between builds using the same database schema. A schema change requires restoring the matching application and database backup together.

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

Check that release manifests match the rollback build. If versions were republished under the new build, validate and publish again in component dependency order under the rollback build before restoring admission. Image readiness alone does not establish that flows are executable. Repeat the business smoke test and record the reason, impact window, and actual running digests.

## Database Backup Restoration

Database backup restoration is a separate destructive operation. Use it only when application rollback is insufficient and data must return to the backup point. Writes after that point will be lost, so stop ingress, obtain separate approval, and preserve another backup of the failed state first:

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

Never edit, delete, or rewrite a released or applied Flyway migration, and never modify `flyway_schema_history` manually. Restore application tables and Flyway history together from the same backup, then repeat health, data-integrity, and business smoke checks.
