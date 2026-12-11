# YiCore Secret Rotation Runbook

[Simplified Chinese](secret-rotation-runbook.md) · **English**

Database/Redis passwords, JWT secrets, bootstrap tokens and AES master keys must stay out of source releases, build artifacts and diagnostic archives. Keep existing local databases, durable volumes and keys outside release and Docker build contexts; do not delete them merely to prepare a release.

## Rotation sequence

1. Generate and stage separate values in the secret store for `YICORE_DB_ROOT_PASSWORD`, `YICORE_DB_PASSWORD`, `YICORE_REDIS_PASSWORD`, `YICORE_JWT_SECRET`, `YICORE_BOOTSTRAP_TOKEN`, `YICORE_INTERACTION_MASTER_KEY` and `YICORE_DATASOURCE_MASTER_KEY`.
2. For MySQL, change the database account first using the procedure below. Initialization environment variables alone do not rotate existing accounts. For Redis, JWT and bootstrap tokens, update the relevant service and application injection sources, then recreate the affected services in dependency order and verify readiness, login, async execution, Webhooks and data-source access. Do not switch AES keys before step 4.
3. Confirm old sessions/tokens are invalidated. Rebuild database/Redis connection pools and verify new credentials with fresh connections, then verify the retired credentials are rejected; an already authenticated connection is insufficient evidence.
4. The interaction and data-source encryptors each read one master key; there is no dual-key read or automatic re-encryption rotation interface. Replacing a master key makes existing ciphertext unreadable. Keep the current key and controlled backups until decryption, re-encryption and restoration have been validated in isolation, then schedule the production migration.
5. Run deployment smoke tests and inspect audit logs. Before release, run `node scripts/verify-no-local-secrets.mjs`. If a controlled local `.env` contains credentials, validate a separate release copy with empty values instead of deleting active credentials/data. The scanner does not inspect Git history or identify every secret; review release contents manually.

## Rotating accounts in an initialized MySQL database

Compose retains `mysql-data`. `MYSQL_PASSWORD` and `MYSQL_ROOT_PASSWORD`, supplied by `YICORE_DB_PASSWORD` and `YICORE_DB_ROOT_PASSWORD`, create accounts only when initializing an empty data directory. Changing them does not change an existing account; deleting the volume is not a rotation procedure. See the [official MySQL image documentation](https://github.com/docker-library/docs/blob/master/mysql/README.md) and [MySQL 8.0 password management](https://dev.mysql.com/doc/refman/8.0/en/password-management.html).

### Application account: database first, application second, revoke last

1. Confirm the exact `User`/`Host`, authentication plugin, server version, rotation privileges and recovery access. Replace the example `'yicore'@'%'` with the account actually used by Server; a fresh application connection can run `SELECT CURRENT_USER();` to identify it. MySQL 8.0.14 and newer support dual passwords. The current primary password must be nonempty, and the authentication plugin cannot change in the same statement. Use an authorized administration account; do not grant account-management privileges to the application.
2. Stage a new random password in the secret store without changing the application's active value. Run the following in a controlled administration session, replacing the placeholder without exposing the real value in process arguments, tickets or chat. In Compose, `docker compose exec -e MYSQL_HISTFILE=/dev/null mysql mysql -uroot -p` opens an interactive session without client history and prompts for the password. Follow the deployment's database-log confidentiality policy as well.

   ```sql
   ALTER USER 'yicore'@'%'
     IDENTIFIED BY '<new-app-password>' RETAIN CURRENT PASSWORD;
   ```

   The new password becomes primary and the old password remains secondary. From the application's actual connection path, establish separate connections using each password and run `SELECT CURRENT_USER(), 1;` to verify both credentials and the account identity. Do not repeat `RETAIN CURRENT PASSWORD` blindly: it replaces any existing secondary password.
3. Switch `YICORE_DB_PASSWORD` to the verified new value and recreate every Server instance to refresh its environment and connection pool. With the same Compose `-f` overrides as the active deployment, run `docker compose up -d --no-deps --no-build --force-recreate --wait yicore-server`. MySQL does not need to restart for an application-account password change. Synchronize its configuration source for future container recreation; this synchronization is not the account-password change itself.
4. Verify every Server's readiness, login, business-flow listing and side-effect-free execution smoke test, connection errors and pool recreation. Establish another fresh database connection using the new password. Only after all consumers have switched, run:

   ```sql
   ALTER USER 'yicore'@'%' DISCARD OLD PASSWORD;
   ```

5. Using new connections, require the new password to succeed and the old password to be rejected. Remove active references to the retired value and apply the controlled retention policy to historical backups. Existing authenticated connections may survive password revocation. Record the account, time, version and validation results, never the password.

### Rotate root accounts separately

Server does not use `YICORE_DB_ROOT_PASSWORD`, and changing the application account does not rotate root. Identify each root Host account actually in use; do not create remote root access. For the default `'root'@'localhost'`, use the same staged procedure:

```sql
ALTER USER 'root'@'localhost'
  IDENTIFIED BY '<new-root-password>' RETAIN CURRENT PASSWORD;
```

First establish a separate administration connection with the new password. Then update `YICORE_DB_ROOT_PASSWORD` and backup/operator clients. The current Compose health check and backup commands read the MySQL container's `MYSQL_ROOT_PASSWORD`; editing the host injection source does not update a running container. During a maintenance window, recreate MySQL with the existing deployment overrides while retaining `mysql-data`, restore database and Server connectivity, and only then run:

```sql
ALTER USER 'root'@'localhost' DISCARD OLD PASSWORD;
```

Keep the verified new administration credential and an independent recovery path available; an old administration session will disconnect during container recreation. Verify a new admin connection, backup reads, new-password success and old-password rejection. Repeat for any other root Host accounts actually in use.

### Without dual-password support, and rollback

- If the version, plugin or privileges do not support dual passwords, schedule downtime, stop application admission and drain in-flight work. Use an administrator to execute `ALTER USER` without `RETAIN CURRENT PASSWORD`, then update application injection, recreate pools and verify. Do not first switch the application to a password the database does not accept.
- Before discarding the old password, a failed application rollout can return to the old configuration and recreate Server only if the old credential is not compromised. MySQL still accepts it as secondary. Keep administration access and diagnose the failure; do not discard the old password yet. If the old credential is compromised, stop affected ingress and finish the new-credential rollout instead.
- After discarding it, restoring an old `.env` cannot restore connectivity. An administrator must first change the database account to a controlled valid recovery credential, then update application configuration/pools and verify fresh connections. Root recovery likewise requires the account and operator clients to agree; never delete a durable volume to recover a password.
- Before production, rehearse overlap, application cutover, revocation and failure recovery against an initialized isolated database. SQL syntax checks or health checks alone are not complete acceptance.

## Exposure response

If a value appears in a workspace, log, backup, artifact or external system, revoke/rotate the affected credential and preserve the incident timeline and affected-environment record. Never copy the exposed value into an issue, report or chat.
