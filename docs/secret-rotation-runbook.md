# YiCore Secret Rotation Runbook

**简体中文** · [English](secret-rotation-runbook_EN.md)

本项目不把数据库密码、Redis 密码、JWT secret、Bootstrap Token 或 AES 主密钥发布到仓库、构建产物或诊断归档。发布模板使用空值或占位符；本地 `.env` 可保存受控开发配置，但不得进入发布内容。已有本地数据库、持久卷和私钥无需因开源发布删除，应保留在发布与 Docker 构建上下文之外。

## 轮换步骤

1. 在 secret store 中生成并保存新值，分别处理 `YICORE_DB_ROOT_PASSWORD`、`YICORE_DB_PASSWORD`、`YICORE_REDIS_PASSWORD`、`YICORE_JWT_SECRET`、`YICORE_BOOTSTRAP_TOKEN`、`YICORE_INTERACTION_MASTER_KEY` 和 `YICORE_DATASOURCE_MASTER_KEY`。
2. MySQL 必须按下文先变更数据库账户，再切换应用配置；不能只修改初始化环境变量。Redis、JWT 与 Bootstrap Token 分别更新其服务端和应用端注入配置，再按依赖顺序重建相应服务，确认健康检查、登录、异步执行、Webhook 和数据源访问；AES 主密钥必须先满足第 4 步再切换。
3. JWT 与 Bootstrap Token 轮换后确认旧会话和旧 token 失效；数据库/Redis 轮换后重建连接池，用新连接验证新凭证并确认旧凭证被拒绝，不能只检查已经建立的连接。
4. AES 主密钥轮换前必须确认并验证已有密文迁移方案；当前交互与数据源加密器各自只使用一个主密钥，没有双密钥读取或自动重加密轮换接口，直接替换会使旧密文无法解密。没有已验证迁移方案时不要切换，保留旧密钥与受控备份，先在隔离环境完成解密、重加密与恢复验证，再安排生产迁移。
5. 轮换后运行部署 smoke test 和审计日志检查；发布前运行 `node scripts/verify-no-local-secrets.mjs`，检查 `.env` 与候选发布文件中的凭证赋值、已知令牌前缀、私钥 PEM/容器与带凭证 URI。若本地 `.env` 含受控凭证，检查会报告该位置；应在隔离的空值发布副本验证，而不是删除或清空仍在使用的本地数据与凭证。此工具不扫描 Git 历史，也不能自动发现所有秘密，仍须人工复核发布清单和归档内容。

## MySQL 持久数据库账户轮换

Compose 使用 `mysql-data` 持久卷。`MYSQL_PASSWORD` / `MYSQL_ROOT_PASSWORD`（分别由 `YICORE_DB_PASSWORD` / `YICORE_DB_ROOT_PASSWORD` 注入）只在空数据目录初始化时创建账户；已有数据库不会因这些环境变量改变而自动改密，删除卷重建也不是轮换方法。参见 [MySQL 官方镜像说明](https://github.com/docker-library/docs/blob/master/mysql/README.md)和 [MySQL 8.0 密码管理](https://dev.mysql.com/doc/refman/8.0/en/password-management.html)。

### 应用账户：先数据库，后应用，最后撤销旧密码

1. 确认实际账户的 `User`、`Host` 和认证插件、数据库版本、轮换权限及恢复入口。下例使用 `'yicore'@'%'`，必须替换为 Server 连接实际命中的账户；可由应用账户新连接执行 `SELECT CURRENT_USER();` 核对，不能给另一个同名 Host 账户改密。MySQL 8.0.14 起支持双密码；保留当前密码需要当前主密码非空，且不能在同一语句切换认证插件。使用有相应 `ALTER USER` / 账户管理权限的管理连接，不给应用增加管理权限。
2. 在受控 secret store 中暂存新随机密码，暂不替换应用当前使用的值。使用受控管理会话执行以下 SQL，示例占位符必须替换，且不得把真实值放进命令行参数、工单或聊天。Compose 下可用 `docker compose exec -e MYSQL_HISTFILE=/dev/null mysql mysql -uroot -p` 进入禁用客户端历史的交互会话，密码由提示输入；同时遵循部署的数据库日志保密策略。

   ```sql
   ALTER USER 'yicore'@'%'
     IDENTIFIED BY '<new-app-password>' RETAIN CURRENT PASSWORD;
   ```

   新密码成为主密码，原密码暂时作为辅助密码，现有应用仍可建立连接。从 Server 实际使用的连接路径分别用新旧密码建立独立连接，执行 `SELECT CURRENT_USER(), 1;`，确认命中正确账户且两者都可用。不要连续执行多次 `RETAIN CURRENT PASSWORD`，它会替换现有辅助密码。
3. 将 `YICORE_DB_PASSWORD` 切换为已经验证的新密码，重新创建所有 Server 实例以更新注入值和连接池。Compose 使用与当前部署相同的 `-f` 覆盖文件，执行 `docker compose up -d --no-deps --no-build --force-recreate --wait yicore-server`。不需要为应用账户改密重启 MySQL；同步其配置源，避免以后重建容器时重新注入旧值，但配置更新本身仍不是账户改密操作。
4. 在所有 Server 实例验证 readiness、登录、读取业务流程列表和无副作用的执行 smoke，检查连接错误与连接池重建；再次用新密码建立独立数据库连接。确认所有消费者完成切换后，在管理会话中执行：

   ```sql
   ALTER USER 'yicore'@'%' DISCARD OLD PASSWORD;
   ```

5. 用全新连接确认新密码成功、旧密码明确被拒绝，并清除 secret store 中已退役值的活动引用，按受控保留策略处理历史备份。旧的已认证连接可能仍存活，所以现有连接继续工作不能证明旧凭证已经被撤销。记录执行账户、时间、版本和验证结果，不记录密码值。

### root 账户单独处理

`YICORE_DB_ROOT_PASSWORD` 不供 Server 使用，应用账户轮换不会改变 root 密码。逐个确认实际存在且使用中的 root Host 账户，只修改这些账户，不新建远程 root 入口。对默认 `'root'@'localhost'`，由受控管理会话执行同样的双密码流程：

```sql
ALTER USER 'root'@'localhost'
  IDENTIFIED BY '<new-root-password>' RETAIN CURRENT PASSWORD;
```

先用新 root 密码建立独立管理连接，再更新 `YICORE_DB_ROOT_PASSWORD` 及备份/运维客户端的凭证。当前 Compose 的 MySQL 健康检查和备份命令依赖容器内 `MYSQL_ROOT_PASSWORD`；修改宿主注入文件不会更新现有容器环境，因此在维护窗口用原部署覆盖文件重建 MySQL 容器（保留 `mysql-data`），待数据库及 Server 连接恢复后再执行以下语句。已验证的新管理凭证和独立恢复入口必须可用，不要依赖将随重建断开的旧管理会话。

```sql
ALTER USER 'root'@'localhost' DISCARD OLD PASSWORD;
```

分别验证新管理连接、备份读取以及新旧密码接受/拒绝结果；对其他实际使用中的 root Host 账户重复相同核验。

### 不支持双密码与失败回滚

- 若版本、插件或权限不支持双密码，安排维护窗口，先停止应用受理并排空在途任务，再用管理连接执行不带 `RETAIN CURRENT PASSWORD` 的 `ALTER USER`，随后更新应用注入、重建连接池并验证；不能先切应用配置让它反复使用数据库尚未接受的新密码。
- 撤销旧密码前，若应用切换失败且旧凭证未泄露，可暂时恢复旧应用配置并重建 Server；数据库仍接受辅助密码，保持管理连接可用并排查原因，不执行 `DISCARD OLD PASSWORD`。若旧凭证已泄露，不得回退使用它，应停止受影响入口并完成新凭证切换。
- 撤销旧密码后，单独恢复旧 `.env` 不会恢复连接；必须由管理账户先把数据库密码调整为受控的有效恢复值，再同步应用配置与连接池，完成新连接验证。root 轮换故障同样要求数据库账户与管理客户端一致，不能删除持久卷来“恢复”密码。
- 正式操作前，在已初始化的隔离持久数据库中演练新旧密码过渡、应用切换、撤销和失败回滚；不得把 SQL 语法检查或健康检查成功当成全部验收。

## 泄露响应

发现值出现在工作区、日志、备份、artifact 或外部系统时，立即撤销/轮换对应凭据，保存事件时间线和受影响环境，不要把原值复制到 issue、报告或聊天中。
