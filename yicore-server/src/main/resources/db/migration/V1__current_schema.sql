-- YiCore initial schema for an empty MySQL 8 database.

CREATE TABLE yc_tenant (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_code VARCHAR(64) NOT NULL,
    tenant_name VARCHAR(128) NOT NULL,
    description VARCHAR(512) NOT NULL DEFAULT '',
    enabled TINYINT NOT NULL DEFAULT 1,
    revision INT NOT NULL DEFAULT 1,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_yc_tenant_code (tenant_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE `yc_user` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `username` VARCHAR(64) NOT NULL,
  `password_hash` VARCHAR(128) NOT NULL,
  `token_version` BIGINT NOT NULL DEFAULT 1,
  `del_flag` TINYINT NOT NULL DEFAULT 0,
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_username` (`username`),
  CONSTRAINT `chk_yc_user_token_version` CHECK (`token_version` > 0),
  display_name VARCHAR(128) NOT NULL DEFAULT '',
  enabled TINYINT NOT NULL DEFAULT 1,
  must_change_password TINYINT NOT NULL DEFAULT 0,
  authz_revision BIGINT NOT NULL DEFAULT 1,
  revision INT NOT NULL DEFAULT 1,
  tenant_id BIGINT NOT NULL DEFAULT 1,
  KEY idx_yc_user_tenant (tenant_id, del_flag, id),
  CONSTRAINT fk_yc_user_tenant FOREIGN KEY (tenant_id) REFERENCES yc_tenant(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台用户';

CREATE TABLE `yc_sys_config` (
  `config_key` VARCHAR(64) NOT NULL,
  `config_value` VARCHAR(512) DEFAULT NULL,
  `update_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='奕枢系统配置';

CREATE TABLE `yc_chain_version` (
  `id`                   bigint       NOT NULL COMMENT 'Primary key',
  `chain_id`             bigint       NOT NULL COMMENT 'Owning chain id',
  `version_no`           int          NOT NULL COMMENT 'Chain-local version',
  `action`               varchar(32)  NOT NULL COMMENT 'CREATE/SAVE_DRAFT/PUBLISH/ROLLBACK',
  `ir_json`              longtext     NOT NULL COMMENT 'Immutable IR JSON',
  `ir_schema_version`    varchar(16)  NOT NULL COMMENT 'IR schema version',
  `compiled_hash`        char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Compiled hash',
  `validate_report_json` longtext     NULL COMMENT 'Static validation report',
  `remark`               varchar(512) NULL DEFAULT NULL COMMENT 'Audit remark',
  `create_by`            varchar(64)  NULL DEFAULT '' COMMENT 'Actor',
  `create_time`          datetime     NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created at',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_chain_version` (`chain_id`, `version_no`) USING BTREE,
  KEY `idx_yc_chain_version_time` (`chain_id`, `create_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Immutable chain versions' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_chain` (
  `id`                   bigint       NOT NULL COMMENT 'Primary key',
  `chain_name`           varchar(128) NOT NULL COMMENT 'Globally unique chain code',
  `chain_desc`           varchar(255) NULL DEFAULT NULL COMMENT 'Display name or remark',
  `ir_json`              longtext     NOT NULL COMMENT 'Current draft IR JSON',
  `ir_schema_version`    varchar(16)  NOT NULL COMMENT 'Current draft IR schema version',
  `compiled_hash`        char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Current draft compiled hash',
  `registry_revision`    bigint       NOT NULL DEFAULT 0 COMMENT 'Registry governance revision',
  `enable`               tinyint(1)   NOT NULL DEFAULT 1 COMMENT '1 enabled, 0 disabled',
  `version`              int          NOT NULL DEFAULT 1 COMMENT 'Optimistic lock version',
  `draft_version_no`     int          NOT NULL COMMENT 'Current draft version',
  `published_version_no` int          NULL DEFAULT NULL COMMENT 'Published version or null',
  `publish_status`       varchar(32)  NOT NULL DEFAULT 'DRAFT_ONLY' COMMENT 'Publication status',
  `create_by`            varchar(64)  NULL DEFAULT '' COMMENT 'Creator',
  `create_time`          datetime     NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created at',
  `update_by`            varchar(64)  NULL DEFAULT '' COMMENT 'Updater',
  `update_time`          datetime     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Updated at',
  `del_flag`             char(1)      NULL DEFAULT '0' COMMENT '0 active, 2 deleted',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_chain_name` (`chain_name`) USING BTREE,
  KEY `idx_yc_chain_enable` (`enable`) USING BTREE,
  CONSTRAINT `fk_yc_chain_draft_version`
    FOREIGN KEY (`id`, `draft_version_no`)
    REFERENCES `yc_chain_version` (`chain_id`, `version_no`),
  CONSTRAINT `fk_yc_chain_published_version`
    FOREIGN KEY (`id`, `published_version_no`)
    REFERENCES `yc_chain_version` (`chain_id`, `version_no`),
  CONSTRAINT `chk_yc_chain_registry_revision` CHECK (`registry_revision` >= 0),
  tenant_id BIGINT NOT NULL DEFAULT 1,
  KEY idx_yc_chain_tenant (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Chain definitions' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_script_version` (
  `id`                   bigint       NOT NULL COMMENT 'Primary key',
  `script_id`            bigint       NOT NULL COMMENT 'Owning script id',
  `version_no`           int          NOT NULL COMMENT 'Script-local version',
  `action`               varchar(32)  NOT NULL COMMENT 'CREATE/SAVE_DRAFT/PUBLISH/ROLLBACK',
  `language`             varchar(16)  NOT NULL COMMENT 'groovy/js',
  `source`               mediumtext   NOT NULL COMMENT 'Immutable script source',
  `source_hash`          char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Source hash',
  `validate_report_json` longtext     NULL COMMENT 'Static validation report',
  `remark`               varchar(500) NULL DEFAULT NULL COMMENT 'Audit remark',
  `create_by`            varchar(64)  NULL DEFAULT NULL COMMENT 'Actor',
  `create_time`          datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created at',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_script_version` (`script_id`, `version_no`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Immutable script versions' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_script` (
  `id`                   bigint       NOT NULL COMMENT 'Primary key',
  `script_code`          varchar(128) NOT NULL COMMENT 'Globally unique script code',
  `script_name`          varchar(255) NULL DEFAULT NULL COMMENT 'Display name',
  `language`             varchar(32)  NOT NULL COMMENT 'groovy/js',
  `script_data`          mediumtext   NOT NULL COMMENT 'Current draft source',
  `source_hash`          char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Current draft source hash',
  `draft_version_no`     int          NOT NULL COMMENT 'Current draft version',
  `published_version_no` int          NULL DEFAULT NULL COMMENT 'Published version or null',
  `publish_status`       varchar(32)  NOT NULL DEFAULT 'DRAFT_ONLY' COMMENT 'Publication status',
  `registry_revision`    bigint       NOT NULL DEFAULT 0 COMMENT 'Registry governance revision',
  `enable`               tinyint(1)   NOT NULL DEFAULT 1 COMMENT '1 enabled, 0 disabled',
  `version`              int          NOT NULL DEFAULT 1 COMMENT 'Optimistic lock version',
  `create_by`            varchar(64)  NULL DEFAULT '' COMMENT 'Creator',
  `create_time`          datetime     NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created at',
  `update_by`            varchar(64)  NULL DEFAULT '' COMMENT 'Updater',
  `update_time`          datetime     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Updated at',
  `del_flag`             char(1)      NULL DEFAULT '0' COMMENT '0 active, 2 deleted',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_script_code` (`script_code`) USING BTREE,
  KEY `idx_yc_script_enable` (`enable`) USING BTREE,
  CONSTRAINT `fk_yc_script_draft_version`
    FOREIGN KEY (`id`, `draft_version_no`)
    REFERENCES `yc_script_version` (`script_id`, `version_no`),
  CONSTRAINT `fk_yc_script_published_version`
    FOREIGN KEY (`id`, `published_version_no`)
    REFERENCES `yc_script_version` (`script_id`, `version_no`),
  CONSTRAINT `chk_yc_script_registry_revision` CHECK (`registry_revision` >= 0),
  tenant_id BIGINT NOT NULL DEFAULT 1,
  KEY idx_yc_script_tenant (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Script definitions' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_exec_log` (
  `id`                  bigint        NOT NULL COMMENT 'Primary key',
  `trace_id`            varchar(64)   NOT NULL COMMENT 'Trace id',
  `chain_name`          varchar(128)  NOT NULL COMMENT 'Chain code',
  `chain_version`       varchar(64)   NULL DEFAULT NULL COMMENT 'Executed chain version',
  `compiled_hash`       char(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'Executed compiled hash',
  `trace_status`        varchar(16)   NOT NULL DEFAULT 'PENDING' COMMENT 'Trace status',
  `last_event_sequence` bigint        NOT NULL DEFAULT 0 COMMENT 'Largest persisted event sequence',
  `execute_mode`        varchar(16)   NOT NULL DEFAULT 'debug' COMMENT 'Execute mode',
  `environment_code`    varchar(32)   NOT NULL DEFAULT 'production',
  `request_id`          varchar(64)   NULL DEFAULT NULL COMMENT 'Request id',
  `idempotency_key`     varchar(128)  NULL DEFAULT NULL COMMENT 'Idempotency key',
  `async_flag`          tinyint(1)    NOT NULL DEFAULT 0 COMMENT 'Async request flag',
  `callback_url`        varchar(512)  NULL DEFAULT NULL COMMENT 'Callback URL',
  `callback_status`     varchar(16)   NULL DEFAULT NULL COMMENT 'Callback status',
  `callback_attempts`   int           NOT NULL DEFAULT 0 COMMENT 'Callback attempts',
  `operator_id`         varchar(64)   NULL DEFAULT NULL COMMENT 'Operator id',
  `operator_name`       varchar(64)   NULL DEFAULT NULL COMMENT 'Operator name',
  `request_json`        mediumtext    NULL COMMENT 'Redacted request summary',
  `response_json`       mediumtext    NULL COMMENT 'Redacted response summary',
  `success`             tinyint(1)    NULL DEFAULT NULL COMMENT 'Terminal success flag',
  `unfinished_flag`     tinyint(1)    GENERATED ALWAYS AS (`success` IS NULL AND `trace_status` IN ('PENDING', 'RUNNING')) STORED,
  `error_msg`           varchar(1000) NULL DEFAULT NULL COMMENT 'Error message',
  `error_stack`         mediumtext    NULL COMMENT 'Error stack',
  `start_time`          datetime      NULL DEFAULT NULL COMMENT 'Started at',
  `end_time`            datetime      NULL DEFAULT NULL COMMENT 'Completed at',
  `duration_ms`         bigint        NULL DEFAULT NULL COMMENT 'Duration in milliseconds',
  `create_time`         datetime      NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created at',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_exec_log_trace` (`trace_id`) USING BTREE,
  KEY `idx_yc_exec_log_unfinished_scan` (`unfinished_flag`, `id`) USING BTREE,
  KEY `idx_yc_exec_log_operator_time` (`operator_id`, `start_time`) USING BTREE,
  KEY `idx_yc_exec_log_idempotency` (`idempotency_key`) USING BTREE,
  KEY `idx_yc_exec_log_retention` (`end_time`, `id`) USING BTREE,
  KEY `idx_yc_exec_log_trace_workspace`
    (`start_time`, `success`, `trace_status`, `duration_ms`) USING BTREE,
  INDEX idx_yc_exec_log_chain_start
    (chain_name, start_time, execute_mode),
  tenant_id BIGINT NOT NULL DEFAULT 1,
  KEY idx_yc_exec_tenant (tenant_id, start_time, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Execution traces' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_exec_step` (
  `id`               bigint        NOT NULL COMMENT 'Primary key',
  `exec_id`          bigint        NOT NULL COMMENT 'Execution id',
  `trace_id`         varchar(64)   NOT NULL COMMENT 'Trace id',
  `step_order`       int           NOT NULL COMMENT 'Event sequence',
  `node_id`          varchar(128)  NULL DEFAULT NULL COMMENT 'Node id',
  `node_name`        varchar(255)  NULL DEFAULT NULL COMMENT 'Node name',
  `node_type`        varchar(64)   NULL DEFAULT NULL COMMENT 'Node type',
  `event_type`       varchar(32)   NULL DEFAULT NULL COMMENT 'Runtime event type',
  `attempt`          int           NOT NULL DEFAULT 1 COMMENT 'Attempt number',
  `chain_code`       varchar(128)  NULL DEFAULT NULL COMMENT 'Owning chain code',
  `chain_version`    varchar(64)   NULL DEFAULT NULL COMMENT 'Owning chain version',
  `detail_json`      longtext      NULL COMMENT 'Redacted event detail',
  `success`          tinyint(1)    NULL DEFAULT NULL COMMENT 'Success flag',
  `error_msg`        varchar(1000) NULL DEFAULT NULL COMMENT 'Error message',
  `start_time`       datetime      NULL DEFAULT NULL COMMENT 'Started at',
  `end_time`         datetime      NULL DEFAULT NULL COMMENT 'Completed at',
  `duration_ms`      bigint        NULL DEFAULT NULL COMMENT 'Duration in milliseconds',
  `context_snapshot` mediumtext    NULL COMMENT 'Bounded context snapshot',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_exec_step_sequence` (`exec_id`, `step_order`) USING BTREE,
  KEY `idx_yc_exec_step_exec` (`exec_id`) USING BTREE,
  KEY `idx_yc_exec_step_trace` (`trace_id`) USING BTREE,
  INDEX idx_yc_exec_step_metrics
    (exec_id, event_type, node_id, node_name, node_type, success, duration_ms, chain_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Ordered execution events' ROW_FORMAT=DYNAMIC;

CREATE TABLE yc_environment (
    environment_code VARCHAR(32) NOT NULL PRIMARY KEY,
    environment_name VARCHAR(64) NOT NULL,
    sequence_no INT NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 1,
    UNIQUE KEY uk_yc_environment_sequence (sequence_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO yc_environment (environment_code, environment_name, sequence_no) VALUES
('development', '开发', 1),
('test', '测试', 2),
('production', '生产', 3);

CREATE TABLE `yc_interaction_consumer` (
  `id`                       BIGINT       NOT NULL COMMENT 'Primary key',
  `consumer_code`            VARCHAR(64)  NOT NULL COMMENT 'Immutable consumer code',
  `consumer_name`            VARCHAR(128) NOT NULL COMMENT 'Consumer display name',
  `crypto_suite`             VARCHAR(16)  NOT NULL COMMENT 'RSA_AES or SM2_SM4',
  `callback_origin`          VARCHAR(512) NOT NULL COMMENT 'Trusted callback origin',
  `consumer_public_key`      TEXT         NOT NULL COMMENT 'Consumer public key PEM',
  `consumer_key_fingerprint` CHAR(64)     NOT NULL COMMENT 'Consumer key SHA-256 fingerprint',
  `enable`                   TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '1 enabled, 0 disabled',
  `create_by`                VARCHAR(64)  NULL DEFAULT '' COMMENT 'Creator',
  `create_time`              DATETIME     NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created at',
  `update_by`                VARCHAR(64)  NULL DEFAULT '' COMMENT 'Updater',
  `update_time`              DATETIME     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Updated at',
  `del_flag`                 CHAR(1)      NOT NULL DEFAULT '0' COMMENT '0 active, 2 deleted',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_interaction_consumer_code` (`consumer_code`) USING BTREE,
  KEY `idx_yc_interaction_consumer_status` (`del_flag`, `enable`) USING BTREE,
  revision INT NOT NULL DEFAULT 0,
  tenant_id BIGINT NOT NULL DEFAULT 1,
  environment_code VARCHAR(32) NOT NULL DEFAULT 'production',
  KEY idx_yc_consumer_environment (environment_code, tenant_id, id),
  CONSTRAINT fk_yc_consumer_environment FOREIGN KEY (environment_code) REFERENCES yc_environment(environment_code),
  KEY idx_yc_consumer_tenant (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Encrypted interaction consumers' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_interaction_own_key` (
  `id`                     BIGINT      NOT NULL COMMENT 'Primary key',
  `scope_type`             VARCHAR(16) NOT NULL COMMENT 'GLOBAL or CONSUMER',
  `scope_ref`              VARCHAR(64) NOT NULL COMMENT 'GLOBAL or consumer code',
  `crypto_suite`           VARCHAR(16) NOT NULL COMMENT 'RSA_AES or SM2_SM4',
  `public_key`             TEXT        NOT NULL COMMENT 'YiCore public key PEM',
  `private_key_ciphertext` TEXT        NOT NULL COMMENT 'Master-key encrypted private key',
  `key_fingerprint`        CHAR(64)    NOT NULL COMMENT 'Public key SHA-256 fingerprint',
  `create_by`              VARCHAR(64) NULL DEFAULT '' COMMENT 'Creator',
  `create_time`            DATETIME    NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created at',
  `update_by`              VARCHAR(64) NULL DEFAULT '' COMMENT 'Updater',
  `update_time`            DATETIME    NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Updated at',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_interaction_own_key_scope` (`scope_type`, `scope_ref`, `crypto_suite`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='YiCore encrypted interaction keys' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_interaction_nonce` (
  `id`            BIGINT      NOT NULL AUTO_INCREMENT COMMENT 'Primary key',
  `consumer_code` VARCHAR(64) NOT NULL COMMENT 'Authenticated consumer code',
  `nonce_hash`    CHAR(64)    NOT NULL COMMENT 'Nonce SHA-256 hash',
  `expires_at`    DATETIME    NOT NULL COMMENT 'Replay reservation expiry',
  `create_time`   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created at',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_interaction_nonce` (`consumer_code`, `nonce_hash`) USING BTREE,
  KEY `idx_yc_interaction_nonce_expires` (`expires_at`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Encrypted interaction replay reservations' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_execution_job` (
  `exec_id`               bigint        NOT NULL COMMENT 'Stable engine execution id',
  `trace_id`              varchar(64)   NOT NULL COMMENT 'Stable trace id',
  `consumer_code`         varchar(128)  NOT NULL COMMENT 'Authenticated webhook consumer',
  `chain_name`            varchar(128)  NOT NULL COMMENT 'Published chain code',
  `environment_code`      varchar(32)   NOT NULL DEFAULT 'production',
  `dedup_key`             char(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'Caller-scoped idempotency digest',
  `payload_ciphertext`    mediumtext    NOT NULL COMMENT 'AES-GCM encrypted immutable request envelope',
  `result_ciphertext`     mediumtext    NULL COMMENT 'AES-GCM encrypted execution result checkpoint',
  `status`                varchar(16)   NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/SUCCEEDED/FAILED/INDETERMINATE/CANCELLED',
  `attempt_count`         int           NOT NULL DEFAULT 0 COMMENT 'Worker processing attempts',
  `max_attempts`          int           NOT NULL COMMENT 'Captured retry ceiling',
  `next_attempt_at`       datetime(6)   NOT NULL COMMENT 'Earliest eligible claim time',
  `lease_owner`           varchar(192)  NULL COMMENT 'Current worker owner',
  `lease_until`           datetime(6)   NULL COMMENT 'Current worker lease expiry',
  `failure_stage`         varchar(16)   NULL COMMENT 'EXECUTION/CALLBACK/WORKER',
  `last_error_code`       varchar(64)   NULL COMMENT 'Bounded failure code',
  `last_error_message`    varchar(1000) NULL COMMENT 'Sanitized failure description',
  `dead_lettered_at`      datetime(6)   NULL COMMENT 'Retry exhaustion or permanent failure time',
  `started_at`            datetime(6)   NULL COMMENT 'First claim time',
  `completed_at`          datetime(6)   NULL COMMENT 'Terminal transition time',
  `create_time`           datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `update_time`           datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`exec_id`) USING BTREE,
  UNIQUE KEY `uk_yc_execution_job_trace` (`trace_id`) USING BTREE,
  UNIQUE KEY `uk_yc_execution_job_dedup` (`dedup_key`) USING BTREE,
  KEY `idx_yc_execution_job_due` (`status`, `next_attempt_at`, `lease_until`, `exec_id`) USING BTREE,
  KEY `idx_yc_execution_job_consumer_created` (`consumer_code`, `create_time`) USING BTREE,
  KEY `idx_yc_execution_job_dead_letter` (`status`, `dead_lettered_at`, `create_time`) USING BTREE,
  KEY `idx_yc_execution_job_retention` (`status`, `completed_at`, `exec_id`) USING BTREE,
  CONSTRAINT `chk_yc_execution_job_status`
    CHECK (`status` IN (
      'QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'INDETERMINATE', 'CANCELLED'
    )),
  CONSTRAINT `chk_yc_execution_job_failure_stage`
    CHECK (`failure_stage` IS NULL OR `failure_stage` IN ('EXECUTION', 'CALLBACK', 'WORKER')),
  CONSTRAINT `chk_yc_execution_job_attempts`
    CHECK (`attempt_count` >= 0 AND `max_attempts` > 0),
  KEY idx_yc_execution_job_admission (status, consumer_code),
  tenant_id BIGINT NOT NULL DEFAULT 1,
  CONSTRAINT fk_yc_execution_job_environment FOREIGN KEY (environment_code) REFERENCES yc_environment(environment_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='Durable asynchronous execution outbox' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_callback_delivery` (
  `delivery_id`         bigint        NOT NULL COMMENT 'Stable callback delivery id',
  `exec_id`             bigint        NOT NULL COMMENT 'Engine execution id',
  `trace_id`            varchar(64)   NOT NULL COMMENT 'Stable trace id',
  `source`              varchar(16)   NOT NULL COMMENT 'SYNC/ASYNC execution source',
  `event_type`          varchar(32)   NOT NULL COMMENT 'Callback event type',
  `consumer_code`       varchar(128)  NOT NULL COMMENT 'Authenticated webhook consumer',
  `callback_path`       varchar(512)  NOT NULL COMMENT 'Validated relative callback path',
  `delivery_key`        char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Stable delivery idempotency digest',
  `payload_ciphertext`  mediumtext    NOT NULL COMMENT 'AES-GCM encrypted immutable callback envelope',
  `status`              varchar(16)   NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/IN_FLIGHT/DELIVERED/DEAD_LETTER',
  `attempt_count`       int           NOT NULL DEFAULT 0 COMMENT 'Started HTTP attempts',
  `max_attempts`        int           NOT NULL COMMENT 'Captured retry ceiling',
  `next_attempt_at`     datetime(6)   NOT NULL COMMENT 'Earliest eligible claim time',
  `lease_owner`         varchar(192)  NULL COMMENT 'Current worker owner',
  `lease_until`         datetime(6)   NULL COMMENT 'Current worker lease expiry',
  `last_http_status`    int           NULL COMMENT 'Last callback HTTP status',
  `last_error_code`     varchar(64)   NULL COMMENT 'Bounded delivery error code',
  `last_error_message`  varchar(1000) NULL COMMENT 'Sanitized delivery error description',
  `first_attempt_at`    datetime(6)   NULL COMMENT 'First HTTP attempt claim time',
  `completed_at`        datetime(6)   NULL COMMENT 'Terminal transition time',
  `dead_lettered_at`    datetime(6)   NULL COMMENT 'Permanent failure or exhaustion time',
  `create_time`         datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `update_time`         datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`delivery_id`) USING BTREE,
  UNIQUE KEY `uk_yc_callback_delivery_exec_event` (`exec_id`, `event_type`) USING BTREE,
  UNIQUE KEY `uk_yc_callback_delivery_key` (`delivery_key`) USING BTREE,
  KEY `idx_yc_callback_delivery_due` (`status`, `next_attempt_at`, `lease_until`, `delivery_id`) USING BTREE,
  KEY `idx_yc_callback_delivery_dead` (`status`, `dead_lettered_at`, `create_time`) USING BTREE,
  KEY `idx_yc_callback_delivery_retention` (`status`, `completed_at`, `delivery_id`) USING BTREE,
  CONSTRAINT `chk_yc_callback_delivery_status`
    CHECK (`status` IN ('PENDING', 'IN_FLIGHT', 'DELIVERED', 'DEAD_LETTER')),
  CONSTRAINT `chk_yc_callback_delivery_source`
    CHECK (`source` IN ('SYNC', 'ASYNC')),
  CONSTRAINT `chk_yc_callback_delivery_attempts`
    CHECK (`attempt_count` >= 0 AND `max_attempts` > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='Durable encrypted callback delivery outbox' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_exec_step_archive` (
  `id`               bigint        NOT NULL COMMENT 'Primary key',
  `exec_id`          bigint        NOT NULL COMMENT 'Execution id',
  `trace_id`         varchar(64)   NOT NULL COMMENT 'Trace id',
  `step_order`       int           NOT NULL COMMENT 'Event sequence',
  `node_id`          varchar(128)  NULL DEFAULT NULL COMMENT 'Node id',
  `node_name`        varchar(255)  NULL DEFAULT NULL COMMENT 'Node name',
  `node_type`        varchar(64)   NULL DEFAULT NULL COMMENT 'Node type',
  `event_type`       varchar(32)   NULL DEFAULT NULL COMMENT 'Runtime event type',
  `attempt`          int           NOT NULL DEFAULT 1 COMMENT 'Attempt number',
  `chain_code`       varchar(128)  NULL DEFAULT NULL COMMENT 'Owning chain code',
  `chain_version`    varchar(64)   NULL DEFAULT NULL COMMENT 'Owning chain version',
  `detail_json`      longtext      NULL COMMENT 'Redacted event detail',
  `success`          tinyint(1)    NULL DEFAULT NULL COMMENT 'Success flag',
  `error_msg`        varchar(1000) NULL DEFAULT NULL COMMENT 'Error message',
  `start_time`       datetime      NULL DEFAULT NULL COMMENT 'Started at',
  `end_time`         datetime      NULL DEFAULT NULL COMMENT 'Completed at',
  `duration_ms`      bigint        NULL DEFAULT NULL COMMENT 'Duration in milliseconds',
  `context_snapshot` mediumtext    NULL COMMENT 'Bounded context snapshot',
  `terminal_at`      datetime(6)   NOT NULL COMMENT 'Terminal transition time',
  `archived_at`      datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT 'Archived at',
  PRIMARY KEY (`id`, `terminal_at`) USING BTREE,
  UNIQUE KEY `uk_yc_exec_step_archive_sequence`
    (`exec_id`, `step_order`, `terminal_at`) USING BTREE,
  KEY `idx_yc_exec_step_archive_exec` (`exec_id`, `terminal_at`) USING BTREE,
  KEY `idx_yc_exec_step_archive_trace` (`trace_id`, `terminal_at`) USING BTREE,
  KEY `idx_yc_exec_step_archive_terminal` (`terminal_at`, `id`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci ROW_FORMAT=DYNAMIC
PARTITION BY RANGE COLUMNS (`terminal_at`) (
  PARTITION `p_history` VALUES LESS THAN ('2026-08-01'),
  PARTITION `p_202608` VALUES LESS THAN ('2026-09-01'),
  PARTITION `p_202609` VALUES LESS THAN ('2026-10-01'),
  PARTITION `p_202610` VALUES LESS THAN ('2026-11-01'),
  PARTITION `p_202611` VALUES LESS THAN ('2026-12-01'),
  PARTITION `p_202612` VALUES LESS THAN ('2027-01-01'),
  PARTITION `p_202701` VALUES LESS THAN ('2027-02-01'),
  PARTITION `p_202702` VALUES LESS THAN ('2027-03-01'),
  PARTITION `p_202703` VALUES LESS THAN ('2027-04-01'),
  PARTITION `p_202704` VALUES LESS THAN ('2027-05-01'),
  PARTITION `p_202705` VALUES LESS THAN ('2027-06-01'),
  PARTITION `p_202706` VALUES LESS THAN ('2027-07-01'),
  PARTITION `p_202707` VALUES LESS THAN ('2027-08-01'),
  PARTITION `p_202708` VALUES LESS THAN ('2027-09-01'),
  PARTITION `p_202709` VALUES LESS THAN ('2027-10-01'),
  PARTITION `p_202710` VALUES LESS THAN ('2027-11-01'),
  PARTITION `p_202711` VALUES LESS THAN ('2027-12-01'),
  PARTITION `p_202712` VALUES LESS THAN ('2028-01-01'),
  PARTITION `p_future` VALUES LESS THAN (MAXVALUE)
);

CREATE TABLE `yc_execution_job_archive` (
  `exec_id`               bigint        NOT NULL COMMENT 'Stable engine execution id',
  `trace_id`              varchar(64)   NOT NULL COMMENT 'Stable trace id',
  `consumer_code`         varchar(128)  NOT NULL COMMENT 'Authenticated webhook consumer',
  `chain_name`            varchar(128)  NOT NULL COMMENT 'Published chain code',
  `environment_code`      varchar(32)   NOT NULL DEFAULT 'production',
  `dedup_key`             char(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'Caller-scoped idempotency digest',
  `payload_ciphertext`    mediumtext    NOT NULL COMMENT 'AES-GCM encrypted immutable request envelope',
  `result_ciphertext`     mediumtext    NULL COMMENT 'AES-GCM encrypted execution result checkpoint',
  `status`                varchar(16)   NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/SUCCEEDED/FAILED/INDETERMINATE/CANCELLED',
  `attempt_count`         int           NOT NULL DEFAULT 0 COMMENT 'Worker processing attempts',
  `max_attempts`          int           NOT NULL COMMENT 'Captured retry ceiling',
  `next_attempt_at`       datetime(6)   NOT NULL COMMENT 'Earliest eligible claim time',
  `lease_owner`           varchar(192)  NULL COMMENT 'Current worker owner',
  `lease_until`           datetime(6)   NULL COMMENT 'Current worker lease expiry',
  `failure_stage`         varchar(16)   NULL COMMENT 'EXECUTION/CALLBACK/WORKER',
  `last_error_code`       varchar(64)   NULL COMMENT 'Bounded failure code',
  `last_error_message`    varchar(1000) NULL COMMENT 'Sanitized failure description',
  `dead_lettered_at`      datetime(6)   NULL COMMENT 'Retry exhaustion or permanent failure time',
  `started_at`            datetime(6)   NULL COMMENT 'First claim time',
  `completed_at`          datetime(6)   NULL COMMENT 'Terminal transition time',
  `create_time`           datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `update_time`           datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  `terminal_at`           datetime(6)   NOT NULL COMMENT 'Terminal transition time',
  `archived_at`           datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT 'Archived at',
  PRIMARY KEY (`exec_id`, `terminal_at`) USING BTREE,
  UNIQUE KEY `uk_yc_execution_job_archive_trace`
    (`trace_id`, `terminal_at`) USING BTREE,
  UNIQUE KEY `uk_yc_execution_job_archive_dedup`
    (`dedup_key`, `terminal_at`) USING BTREE,
  KEY `idx_yc_execution_job_archive_terminal` (`terminal_at`, `exec_id`) USING BTREE,
  CONSTRAINT `chk_yc_execution_job_archive_status`
    CHECK (`status` IN (
      'QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'INDETERMINATE', 'CANCELLED'
    )),
  CONSTRAINT `chk_yc_execution_job_archive_failure_stage`
    CHECK (`failure_stage` IS NULL OR `failure_stage` IN ('EXECUTION', 'CALLBACK', 'WORKER')),
  CONSTRAINT `chk_yc_execution_job_archive_attempts`
    CHECK (`attempt_count` >= 0 AND `max_attempts` > 0),
  tenant_id BIGINT NOT NULL DEFAULT 1
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci ROW_FORMAT=DYNAMIC
PARTITION BY RANGE COLUMNS (`terminal_at`) (
  PARTITION `p_history` VALUES LESS THAN ('2026-08-01'),
  PARTITION `p_202608` VALUES LESS THAN ('2026-09-01'),
  PARTITION `p_202609` VALUES LESS THAN ('2026-10-01'),
  PARTITION `p_202610` VALUES LESS THAN ('2026-11-01'),
  PARTITION `p_202611` VALUES LESS THAN ('2026-12-01'),
  PARTITION `p_202612` VALUES LESS THAN ('2027-01-01'),
  PARTITION `p_202701` VALUES LESS THAN ('2027-02-01'),
  PARTITION `p_202702` VALUES LESS THAN ('2027-03-01'),
  PARTITION `p_202703` VALUES LESS THAN ('2027-04-01'),
  PARTITION `p_202704` VALUES LESS THAN ('2027-05-01'),
  PARTITION `p_202705` VALUES LESS THAN ('2027-06-01'),
  PARTITION `p_202706` VALUES LESS THAN ('2027-07-01'),
  PARTITION `p_202707` VALUES LESS THAN ('2027-08-01'),
  PARTITION `p_202708` VALUES LESS THAN ('2027-09-01'),
  PARTITION `p_202709` VALUES LESS THAN ('2027-10-01'),
  PARTITION `p_202710` VALUES LESS THAN ('2027-11-01'),
  PARTITION `p_202711` VALUES LESS THAN ('2027-12-01'),
  PARTITION `p_202712` VALUES LESS THAN ('2028-01-01'),
  PARTITION `p_future` VALUES LESS THAN (MAXVALUE)
);

CREATE TABLE `yc_callback_delivery_archive` (
  `delivery_id`         bigint        NOT NULL COMMENT 'Stable callback delivery id',
  `exec_id`             bigint        NOT NULL COMMENT 'Engine execution id',
  `trace_id`            varchar(64)   NOT NULL COMMENT 'Stable trace id',
  `source`              varchar(16)   NOT NULL COMMENT 'SYNC/ASYNC execution source',
  `event_type`          varchar(32)   NOT NULL COMMENT 'Callback event type',
  `consumer_code`       varchar(128)  NOT NULL COMMENT 'Authenticated webhook consumer',
  `callback_path`       varchar(512)  NOT NULL COMMENT 'Validated relative callback path',
  `delivery_key`        char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'Stable delivery idempotency digest',
  `payload_ciphertext`  mediumtext    NOT NULL COMMENT 'AES-GCM encrypted immutable callback envelope',
  `status`              varchar(16)   NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/IN_FLIGHT/DELIVERED/DEAD_LETTER',
  `attempt_count`       int           NOT NULL DEFAULT 0 COMMENT 'Started HTTP attempts',
  `max_attempts`        int           NOT NULL COMMENT 'Captured retry ceiling',
  `next_attempt_at`     datetime(6)   NOT NULL COMMENT 'Earliest eligible claim time',
  `lease_owner`         varchar(192)  NULL COMMENT 'Current worker owner',
  `lease_until`         datetime(6)   NULL COMMENT 'Current worker lease expiry',
  `last_http_status`    int           NULL COMMENT 'Last callback HTTP status',
  `last_error_code`     varchar(64)   NULL COMMENT 'Bounded delivery error code',
  `last_error_message`  varchar(1000) NULL COMMENT 'Sanitized delivery error description',
  `first_attempt_at`    datetime(6)   NULL COMMENT 'First HTTP attempt claim time',
  `completed_at`        datetime(6)   NULL COMMENT 'Terminal transition time',
  `dead_lettered_at`    datetime(6)   NULL COMMENT 'Permanent failure or exhaustion time',
  `create_time`         datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `update_time`         datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  `terminal_at`         datetime(6)   NOT NULL COMMENT 'Terminal transition time',
  `archived_at`         datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT 'Archived at',
  PRIMARY KEY (`delivery_id`, `terminal_at`) USING BTREE,
  UNIQUE KEY `uk_yc_callback_delivery_archive_exec_event`
    (`exec_id`, `event_type`, `terminal_at`) USING BTREE,
  UNIQUE KEY `uk_yc_callback_delivery_archive_key`
    (`delivery_key`, `terminal_at`) USING BTREE,
  KEY `idx_yc_callback_delivery_archive_terminal`
    (`terminal_at`, `delivery_id`) USING BTREE,
  CONSTRAINT `chk_yc_callback_delivery_archive_status`
    CHECK (`status` IN ('PENDING', 'IN_FLIGHT', 'DELIVERED', 'DEAD_LETTER')),
  CONSTRAINT `chk_yc_callback_delivery_archive_source`
    CHECK (`source` IN ('SYNC', 'ASYNC')),
  CONSTRAINT `chk_yc_callback_delivery_archive_attempts`
    CHECK (`attempt_count` >= 0 AND `max_attempts` > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci ROW_FORMAT=DYNAMIC
PARTITION BY RANGE COLUMNS (`terminal_at`) (
  PARTITION `p_history` VALUES LESS THAN ('2026-08-01'),
  PARTITION `p_202608` VALUES LESS THAN ('2026-09-01'),
  PARTITION `p_202609` VALUES LESS THAN ('2026-10-01'),
  PARTITION `p_202610` VALUES LESS THAN ('2026-11-01'),
  PARTITION `p_202611` VALUES LESS THAN ('2026-12-01'),
  PARTITION `p_202612` VALUES LESS THAN ('2027-01-01'),
  PARTITION `p_202701` VALUES LESS THAN ('2027-02-01'),
  PARTITION `p_202702` VALUES LESS THAN ('2027-03-01'),
  PARTITION `p_202703` VALUES LESS THAN ('2027-04-01'),
  PARTITION `p_202704` VALUES LESS THAN ('2027-05-01'),
  PARTITION `p_202705` VALUES LESS THAN ('2027-06-01'),
  PARTITION `p_202706` VALUES LESS THAN ('2027-07-01'),
  PARTITION `p_202707` VALUES LESS THAN ('2027-08-01'),
  PARTITION `p_202708` VALUES LESS THAN ('2027-09-01'),
  PARTITION `p_202709` VALUES LESS THAN ('2027-10-01'),
  PARTITION `p_202710` VALUES LESS THAN ('2027-11-01'),
  PARTITION `p_202711` VALUES LESS THAN ('2027-12-01'),
  PARTITION `p_202712` VALUES LESS THAN ('2028-01-01'),
  PARTITION `p_future` VALUES LESS THAN (MAXVALUE)
);

CREATE TABLE `yc_exec_log_archive` (
  `id`                  bigint        NOT NULL COMMENT 'Primary key',
  `trace_id`            varchar(64)   NOT NULL COMMENT 'Trace id',
  `chain_name`          varchar(128)  NOT NULL COMMENT 'Chain code',
  `chain_version`       varchar(64)   NULL DEFAULT NULL COMMENT 'Executed chain version',
  `compiled_hash`       char(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT 'Executed compiled hash',
  `trace_status`        varchar(16)   NOT NULL DEFAULT 'PENDING' COMMENT 'Trace status',
  `last_event_sequence` bigint        NOT NULL DEFAULT 0 COMMENT 'Largest persisted event sequence',
  `execute_mode`        varchar(16)   NOT NULL DEFAULT 'debug' COMMENT 'Execution mode',
  `environment_code`    varchar(32)   NOT NULL DEFAULT 'production',
  `request_id`          varchar(64)   NULL DEFAULT NULL COMMENT 'Request id',
  `idempotency_key`     varchar(128)  NULL DEFAULT NULL COMMENT 'Idempotency key',
  `async_flag`          tinyint(1)    NOT NULL DEFAULT 0 COMMENT 'Async request flag',
  `callback_url`        varchar(512)  NULL DEFAULT NULL COMMENT 'Callback URL',
  `callback_status`     varchar(16)   NULL DEFAULT NULL COMMENT 'Callback status',
  `callback_attempts`   int           NOT NULL DEFAULT 0 COMMENT 'Callback attempts',
  `operator_id`         varchar(64)   NULL DEFAULT NULL COMMENT 'Operator id',
  `operator_name`       varchar(64)   NULL DEFAULT NULL COMMENT 'Operator name',
  `request_json`        mediumtext    NULL COMMENT 'Redacted request summary',
  `response_json`       mediumtext    NULL COMMENT 'Redacted response summary',
  `success`             tinyint(1)    NULL DEFAULT NULL COMMENT 'Terminal success flag',
  `unfinished_flag`     tinyint(1)    GENERATED ALWAYS AS (`success` IS NULL AND `trace_status` IN ('PENDING', 'RUNNING')) STORED,
  `error_msg`           varchar(1000) NULL DEFAULT NULL COMMENT 'Error message',
  `error_stack`         mediumtext    NULL COMMENT 'Error stack',
  `start_time`          datetime      NULL DEFAULT NULL COMMENT 'Started at',
  `end_time`            datetime      NULL DEFAULT NULL COMMENT 'Completed at',
  `duration_ms`         bigint        NULL DEFAULT NULL COMMENT 'Duration in milliseconds',
  `create_time`         datetime      NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Created at',
  `terminal_at`         datetime(6)   NOT NULL COMMENT 'Terminal transition time',
  `archived_at`         datetime(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT 'Archived at',
  PRIMARY KEY (`id`, `terminal_at`) USING BTREE,
  UNIQUE KEY `uk_yc_exec_log_archive_trace`
    (`trace_id`, `terminal_at`) USING BTREE,
  KEY `idx_yc_exec_log_archive_chain_start`
    (`chain_name`, `start_time`, `terminal_at`) USING BTREE,
  KEY `idx_yc_exec_log_archive_terminal` (`terminal_at`, `id`) USING BTREE,
  tenant_id BIGINT NOT NULL DEFAULT 1,
  KEY idx_yc_exec_archive_tenant (tenant_id, start_time, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci ROW_FORMAT=DYNAMIC
PARTITION BY RANGE COLUMNS (`terminal_at`) (
  PARTITION `p_history` VALUES LESS THAN ('2026-08-01'),
  PARTITION `p_202608` VALUES LESS THAN ('2026-09-01'),
  PARTITION `p_202609` VALUES LESS THAN ('2026-10-01'),
  PARTITION `p_202610` VALUES LESS THAN ('2026-11-01'),
  PARTITION `p_202611` VALUES LESS THAN ('2026-12-01'),
  PARTITION `p_202612` VALUES LESS THAN ('2027-01-01'),
  PARTITION `p_202701` VALUES LESS THAN ('2027-02-01'),
  PARTITION `p_202702` VALUES LESS THAN ('2027-03-01'),
  PARTITION `p_202703` VALUES LESS THAN ('2027-04-01'),
  PARTITION `p_202704` VALUES LESS THAN ('2027-05-01'),
  PARTITION `p_202705` VALUES LESS THAN ('2027-06-01'),
  PARTITION `p_202706` VALUES LESS THAN ('2027-07-01'),
  PARTITION `p_202707` VALUES LESS THAN ('2027-08-01'),
  PARTITION `p_202708` VALUES LESS THAN ('2027-09-01'),
  PARTITION `p_202709` VALUES LESS THAN ('2027-10-01'),
  PARTITION `p_202710` VALUES LESS THAN ('2027-11-01'),
  PARTITION `p_202711` VALUES LESS THAN ('2027-12-01'),
  PARTITION `p_202712` VALUES LESS THAN ('2028-01-01'),
  PARTITION `p_future` VALUES LESS THAN (MAXVALUE)
);

CREATE TABLE `yc_ref_index` (
  `id`         bigint       NOT NULL COMMENT 'Primary key',
  `ref_type`   varchar(32)  NOT NULL COMMENT 'SCRIPT/COMPONENT_REF/DATA_OPERATION/VAR',
  `ref_key`    varchar(255) NOT NULL COMMENT 'Reference key',
  `chain_id`   bigint       NOT NULL COMMENT 'Owning chain id',
  `chain_name` varchar(128) NULL DEFAULT NULL COMMENT 'Owning chain code',
  `version_no` int          NOT NULL DEFAULT 0 COMMENT '0 for DRAFT, immutable version for VERSION',
  `source`     varchar(16)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/VERSION',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_yc_ref_index` (`ref_type`, `ref_key`, `chain_id`, `source`, `version_no`) USING BTREE,
  KEY `idx_yc_ref_lookup` (`ref_type`, `ref_key`),
  KEY `idx_yc_ref_chain` (`chain_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='IR reference index' ROW_FORMAT=DYNAMIC;

CREATE TABLE `yc_job_trigger` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `job_key` VARCHAR(64) NOT NULL COMMENT '任务唯一键',
  `chain_id` BIGINT NOT NULL COMMENT '关联链 ID',
  `chain_code` VARCHAR(128) NOT NULL COMMENT '关联链编码',
  `cron` VARCHAR(64) NOT NULL COMMENT 'cron 表达式',
  `zone_id` VARCHAR(64) NOT NULL DEFAULT 'Asia/Shanghai' COMMENT '时区',
  `params_json` TEXT NULL COMMENT '执行参数 JSON',
  `paused` TINYINT NOT NULL DEFAULT 0 COMMENT '1暂停 0运行',
  `provider` VARCHAR(16) NOT NULL DEFAULT 'local' COMMENT 'local|xxl|none',
  `xxl_job_id` BIGINT NULL DEFAULT NULL COMMENT '反向同步后的 XXL 任务 ID',
  `sync_status` VARCHAR(16) NOT NULL DEFAULT 'NONE' COMMENT 'NONE|PENDING|SYNCING|SYNCED|FAILED',
  `sync_msg` VARCHAR(512) NULL DEFAULT NULL COMMENT '同步失败信息',
  `del_flag` TINYINT NOT NULL DEFAULT 0 COMMENT '0正常 1删除',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_job_key` (`job_key`),
  KEY `idx_job_sync_pending` (`provider`, `sync_status`, `update_time`),
  execution_user_id BIGINT NULL,
  environment_code VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'production',
  CONSTRAINT fk_yc_job_environment FOREIGN KEY (environment_code) REFERENCES yc_environment(environment_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='奕枢定时触发配置';

CREATE TABLE `yc_webhook_idempotency` (
    `idempotency_key` CHAR(64)     NOT NULL COMMENT 'Storage key (SHA-256 hex, see WebhookIdempotencyKey)',
    `trace_id`        VARCHAR(64)  NULL COMMENT 'Trace id of the reserved/finished execution',
    `exec_id`         BIGINT       NULL COMMENT 'Execution id of the reserved/finished execution',
    `status`          VARCHAR(32)  NULL COMMENT 'PENDING or terminal status snapshot',
    `success`         TINYINT(1)   NULL COMMENT 'Terminal outcome (null while pending)',
    `message`         VARCHAR(1024) NULL COMMENT 'Terminal message snapshot',
    `duration_ms`     BIGINT       NULL COMMENT 'Terminal duration snapshot',
    `chain_name`      VARCHAR(128) NULL COMMENT 'Chain name snapshot',
    `expires_at`      DATETIME     NOT NULL COMMENT 'Reservation/snapshot expiry',
    `update_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Last write',
    PRIMARY KEY (`idempotency_key`) USING BTREE,
    KEY `idx_yc_webhook_idempotency_expires` (`expires_at`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Webhook idempotency snapshots (DB backend for redis-disabled deployments)' ROW_FORMAT=DYNAMIC;

CREATE TABLE yc_execution_admission (
    id TINYINT NOT NULL PRIMARY KEY,
    CONSTRAINT chk_yc_execution_admission_singleton CHECK (id = 1)
) ENGINE=InnoDB;

CREATE TABLE yc_role (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    role_code VARCHAR(64) NOT NULL,
    role_name VARCHAR(128) NOT NULL,
    description VARCHAR(512) NOT NULL DEFAULT '',
    enabled TINYINT NOT NULL DEFAULT 1,
    revision INT NOT NULL DEFAULT 1,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    UNIQUE KEY uk_yc_role_code (tenant_id, role_code),
    CONSTRAINT fk_yc_role_tenant FOREIGN KEY (tenant_id) REFERENCES yc_tenant(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_permission (
    permission_code VARCHAR(128) NOT NULL PRIMARY KEY,
    permission_name VARCHAR(128) NOT NULL,
    category VARCHAR(64) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_user_role (
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, role_id),
    KEY idx_yc_user_role_role (role_id, user_id),
    CONSTRAINT fk_yc_user_role_user FOREIGN KEY (user_id) REFERENCES yc_user(id) ON DELETE CASCADE,
    CONSTRAINT fk_yc_user_role_role FOREIGN KEY (role_id) REFERENCES yc_role(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_role_permission (
    role_id BIGINT NOT NULL,
    permission_code VARCHAR(128) NOT NULL,
    PRIMARY KEY (role_id, permission_code),
    CONSTRAINT fk_yc_role_permission_role FOREIGN KEY (role_id) REFERENCES yc_role(id) ON DELETE CASCADE,
    CONSTRAINT fk_yc_role_permission_code FOREIGN KEY (permission_code) REFERENCES yc_permission(permission_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_menu (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    parent_id BIGINT NULL,
    menu_code VARCHAR(128) NOT NULL,
    menu_name VARCHAR(128) NOT NULL,
    menu_type VARCHAR(16) NOT NULL,
    component_key VARCHAR(64) NULL,
    icon VARCHAR(64) NOT NULL DEFAULT '',
    sort_order INT NOT NULL DEFAULT 0,
    visible TINYINT NOT NULL DEFAULT 1,
    enabled TINYINT NOT NULL DEFAULT 1,
    permission_code VARCHAR(128) NULL,
    revision INT NOT NULL DEFAULT 1,
    UNIQUE KEY uk_yc_menu_code (menu_code),
    CONSTRAINT fk_yc_menu_parent FOREIGN KEY (parent_id) REFERENCES yc_menu(id),
    CONSTRAINT fk_yc_menu_permission FOREIGN KEY (permission_code) REFERENCES yc_permission(permission_code),
    CONSTRAINT chk_yc_menu_type CHECK (menu_type IN ('DIRECTORY', 'PAGE', 'ACTION'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_resource_grant (
    role_id BIGINT NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    resource_id VARCHAR(128) NOT NULL,
    permission_code VARCHAR(128) NOT NULL,
    PRIMARY KEY (role_id, resource_type, resource_id, permission_code),
    CONSTRAINT fk_yc_resource_grant_role FOREIGN KEY (role_id) REFERENCES yc_role(id) ON DELETE CASCADE,
    CONSTRAINT fk_yc_resource_grant_permission FOREIGN KEY (permission_code) REFERENCES yc_permission(permission_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_audit_log (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor_id BIGINT NULL,
    actor_name VARCHAR(128) NOT NULL,
    action_code VARCHAR(128) NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    resource_id VARCHAR(128) NOT NULL,
    detail_json TEXT NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_yc_audit_time (create_time, id),
    KEY idx_yc_audit_resource (resource_type, resource_id, id),
    tenant_id BIGINT NOT NULL DEFAULT 1,
    KEY idx_yc_audit_tenant (tenant_id, id),
    KEY idx_yc_audit_tenant_time (tenant_id, create_time, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_resource_owner (
    resource_type VARCHAR(32) NOT NULL,
    resource_id VARCHAR(128) NOT NULL,
    user_id BIGINT NOT NULL,
    PRIMARY KEY (resource_type, resource_id),
    KEY idx_yc_resource_owner_user (user_id, resource_type, resource_id),
    CONSTRAINT fk_yc_resource_owner_user FOREIGN KEY (user_id) REFERENCES yc_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_component (
    id BIGINT NOT NULL PRIMARY KEY,
    component_code VARCHAR(128) NOT NULL,
    component_name VARCHAR(128) NOT NULL,
    description VARCHAR(1000) NOT NULL DEFAULT '',
    category VARCHAR(64) NOT NULL DEFAULT '',
    input_schema_json MEDIUMTEXT NOT NULL,
    output_schema_json MEDIUMTEXT NOT NULL,
    implementation_chain_id BIGINT NULL,
    implementation_version_no INT NULL,
    implementation_hash VARCHAR(64) NULL,
    published_version_no INT NULL,
    next_version_no INT NOT NULL DEFAULT 1,
    revision BIGINT NOT NULL DEFAULT 1,
    enabled TINYINT NOT NULL DEFAULT 1,
    del_flag CHAR(1) NOT NULL DEFAULT '0',
    create_by BIGINT NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_yc_component_code (component_code),
    KEY idx_yc_component_impl (implementation_chain_id, implementation_version_no),
    CONSTRAINT fk_yc_component_impl FOREIGN KEY (implementation_chain_id, implementation_version_no)
        REFERENCES yc_chain_version(chain_id, version_no),
    tenant_id BIGINT NOT NULL DEFAULT 1,
    KEY idx_yc_component_tenant (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_component_version (
    component_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    component_name VARCHAR(128) NOT NULL,
    description VARCHAR(1000) NOT NULL,
    category VARCHAR(64) NOT NULL,
    input_schema_json MEDIUMTEXT NOT NULL,
    output_schema_json MEDIUMTEXT NOT NULL,
    implementation_chain_id BIGINT NOT NULL,
    implementation_version_no INT NOT NULL,
    implementation_hash VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PUBLISHED',
    published_by BIGINT NOT NULL,
    publish_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (component_id, version_no),
    KEY idx_yc_component_version_impl (implementation_chain_id, implementation_version_no),
    CONSTRAINT fk_yc_component_version_asset FOREIGN KEY (component_id) REFERENCES yc_component(id),
    CONSTRAINT fk_yc_component_version_impl FOREIGN KEY (implementation_chain_id, implementation_version_no)
        REFERENCES yc_chain_version(chain_id, version_no),
    dependencies_json MEDIUMTEXT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_chain_draft (
    id BIGINT NOT NULL PRIMARY KEY,
    chain_code VARCHAR(128) NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    document_json MEDIUMTEXT NOT NULL,
    document_hash VARCHAR(64) NOT NULL,
    diagnostics_json MEDIUMTEXT NULL,
    validated_revision BIGINT NULL,
    validated_version_no INT NULL,
    validated_hash VARCHAR(64) NULL,
    create_by BIGINT NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_chain_draft_code (chain_code),
    tenant_id BIGINT NOT NULL DEFAULT 1,
    KEY idx_yc_draft_tenant (tenant_id, id),
    owner_component_id BIGINT NULL,
    UNIQUE KEY uk_yc_rule_component (owner_component_id),
    CONSTRAINT fk_yc_rule_component FOREIGN KEY (owner_component_id) REFERENCES yc_component(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_flow_version (
    chain_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    draft_revision BIGINT NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    document_json MEDIUMTEXT NOT NULL,
    document_hash VARCHAR(64) NOT NULL,
    compiler_version VARCHAR(64) NOT NULL,
    compiled_hash VARCHAR(64) NOT NULL,
    node_map_json MEDIUMTEXT NOT NULL,
    dependencies_json MEDIUMTEXT NOT NULL,
    PRIMARY KEY (chain_id, version_no),
    CONSTRAINT fk_flow_version_chain FOREIGN KEY (chain_id, version_no) REFERENCES yc_chain_version(chain_id, version_no),
    CONSTRAINT fk_flow_version_draft FOREIGN KEY (chain_id) REFERENCES yc_chain_draft(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_connection (
    id BIGINT NOT NULL PRIMARY KEY,
    connection_name VARCHAR(128) NOT NULL,
    connector_type VARCHAR(16) NOT NULL,
    environment_name VARCHAR(64) NOT NULL DEFAULT 'default',
    config_cipher MEDIUMTEXT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    enabled TINYINT NOT NULL DEFAULT 1,
    del_flag CHAR(1) NOT NULL DEFAULT '0',
    create_by BIGINT NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    KEY idx_yc_connection_tenant (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_data_operation (
    id BIGINT NOT NULL PRIMARY KEY,
    operation_code VARCHAR(128) NOT NULL,
    operation_name VARCHAR(128) NOT NULL,
    description VARCHAR(1000) NOT NULL DEFAULT '',
    connector_type VARCHAR(16) NOT NULL,
    connection_id BIGINT NULL,
    definition_json MEDIUMTEXT NOT NULL,
    input_schema_json MEDIUMTEXT NOT NULL,
    output_schema_json MEDIUMTEXT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    published_version_no INT NULL,
    enabled TINYINT NOT NULL DEFAULT 1,
    del_flag CHAR(1) NOT NULL DEFAULT '0',
    create_by BIGINT NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_data_operation_code (operation_code),
    CONSTRAINT fk_operation_connection FOREIGN KEY (connection_id) REFERENCES yc_connection(id),
    tenant_id BIGINT NOT NULL DEFAULT 1,
    KEY idx_yc_operation_tenant (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_data_operation_version (
    operation_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    operation_name VARCHAR(128) NOT NULL,
    description VARCHAR(1000) NOT NULL,
    connector_type VARCHAR(16) NOT NULL,
    connection_id BIGINT NULL,
    definition_json MEDIUMTEXT NOT NULL,
    input_schema_json MEDIUMTEXT NOT NULL,
    output_schema_json MEDIUMTEXT NOT NULL,
    definition_hash VARCHAR(64) NOT NULL,
    published_by BIGINT NOT NULL,
    publish_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (operation_id, version_no),
    CONSTRAINT fk_operation_version_asset FOREIGN KEY (operation_id) REFERENCES yc_data_operation(id),
    CONSTRAINT fk_operation_version_connection FOREIGN KEY (connection_id) REFERENCES yc_connection(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_flow_test_case (
    id BIGINT NOT NULL PRIMARY KEY,
    flow_id BIGINT NOT NULL,
    case_name VARCHAR(128) NOT NULL,
    payload_ciphertext MEDIUMTEXT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    create_by BIGINT NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_yc_flow_test_case_flow (flow_id),
    CONSTRAINT fk_yc_flow_test_case_flow FOREIGN KEY (flow_id) REFERENCES yc_chain_draft(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_consumer_flow_grant (
    consumer_id BIGINT NOT NULL,
    chain_id BIGINT NOT NULL,
    granted_by BIGINT NOT NULL,
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (consumer_id, chain_id),
    KEY idx_consumer_flow_chain (chain_id),
    CONSTRAINT fk_consumer_flow_consumer FOREIGN KEY (consumer_id) REFERENCES yc_interaction_consumer(id)
);

CREATE TABLE yc_gateway_provider (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    gateway_code VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    gateway_name VARCHAR(128) NOT NULL,
    description VARCHAR(512) NOT NULL DEFAULT '',
    access_key VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    secret_ciphertext TEXT NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 1,
    actions_json JSON NULL,
    route_sequence BIGINT NOT NULL DEFAULT 0,
    create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    update_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_yc_gateway_code (gateway_code),
    UNIQUE KEY uk_yc_gateway_key (access_key),
    KEY idx_yc_gateway_tenant (tenant_id, id),
    CONSTRAINT fk_yc_gateway_tenant FOREIGN KEY (tenant_id) REFERENCES yc_tenant(id),
    revision INT NOT NULL DEFAULT 1
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_gateway_instance (
    provider_id BIGINT NOT NULL,
    instance_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    endpoint VARCHAR(1024) NOT NULL,
    ip VARCHAR(64) NOT NULL,
    registered_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    heartbeat_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    expires_at DATETIME(3) NOT NULL,
    PRIMARY KEY (provider_id, instance_id),
    KEY idx_yc_gateway_online (provider_id, expires_at),
    CONSTRAINT fk_yc_gateway_instance FOREIGN KEY (provider_id) REFERENCES yc_gateway_provider(id),
    KEY idx_yc_gateway_instance_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_gateway_nonce (
    access_key VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    nonce VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    expires_at DATETIME NOT NULL,
    PRIMARY KEY (access_key, nonce),
    KEY idx_yc_gateway_nonce_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_audit_log_archive (
    id BIGINT NOT NULL,
    actor_id BIGINT NULL,
    actor_name VARCHAR(128) NOT NULL,
    action_code VARCHAR(128) NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    resource_id VARCHAR(128) NOT NULL,
    detail_json TEXT NOT NULL,
    tenant_id BIGINT NOT NULL,
    create_time DATETIME NOT NULL,
    terminal_at DATETIME NOT NULL,
    archived_at DATETIME NOT NULL,
    PRIMARY KEY (id, terminal_at),
    KEY idx_yc_audit_archive_time (terminal_at, id),
    KEY idx_yc_audit_archive_tenant_time (tenant_id, terminal_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
PARTITION BY RANGE COLUMNS (terminal_at) (
    PARTITION p_history VALUES LESS THAN ('2026-12-01'),
    PARTITION p_202612 VALUES LESS THAN ('2027-01-01'),
    PARTITION p_202701 VALUES LESS THAN ('2027-02-01'),
    PARTITION p_202702 VALUES LESS THAN ('2027-03-01'),
    PARTITION p_future VALUES LESS THAN (MAXVALUE)
);

INSERT INTO yc_tenant(id, tenant_code, tenant_name, description) VALUES (1, 'PLATFORM', '平台空间', '平台管理员维护的默认空间');

INSERT INTO `yc_sys_config` (`config_key`, `config_value`) VALUES
  ('initialized', 'false');

INSERT INTO yc_execution_admission (id) VALUES (1);

INSERT INTO yc_sys_config (config_key, config_value) VALUES ('authorization_revision', '1');

INSERT INTO yc_permission (permission_code, permission_name, category) VALUES
('flow:read', '查看流程', 'flow'),
('flow:create', '创建流程', 'flow'),
('flow:edit', '编辑流程', 'flow'),
('flow:delete', '删除流程', 'flow'),
('flow:validate', '校验流程', 'flow'),
('flow:publish', '发布和回滚流程', 'flow'),
('flow:deploy', '晋级流程环境版本', 'flow'),
('flow:execute', '执行和调试流程', 'flow'),
('flow:export', '导出流程资料', 'flow'),
('component:read', '查看组件契约', 'component'),
('component:use', '使用组件', 'component'),
('component:edit', '编辑组件', 'component'),
('component:publish', '发布组件', 'component'),
('component:implementation:read', '查看组件实现', 'component'),
('script:read', '查看脚本', 'script'),
('script:edit', '编辑脚本', 'script'),
('script:publish', '发布脚本', 'script'),
('script:execute', '测试脚本', 'script'),
('datasource:read', '查看数据操作', 'datasource'),
('datasource:manage', '管理数据连接和操作', 'datasource'),
('datasource:use', '使用数据操作', 'datasource'),
('datasource:test', '测试数据连接和操作', 'datasource'),
('trace:read', '查看运行结果', 'trace'),
('trace:internal:read', '查看内部执行轨迹', 'trace'),
('trace:export', '导出执行轨迹', 'trace'),
('metrics:read', '查看运行指标', 'metrics'),
('job:read', '查看运行任务', 'job'),
('job:manage', '管理调度和执行任务', 'job'),
('interaction:read', '查看业务接入配置', 'interaction'),
('interaction:manage', '管理业务接入配置', 'interaction'),
('system:user:read', '查看用户', 'system'),
('system:user:manage', '管理用户', 'system'),
('system:role:read', '查看角色与权限', 'system'),
('system:role:manage', '管理角色与授权', 'system'),
('system:menu:read', '查看菜单', 'system'),
('system:menu:manage', '管理菜单', 'system'),
('system:resource:grant', '管理资源授权', 'system'),
('system:audit:read', '查看操作审计', 'system'),
('system:login:unlock', '解除登录限制', 'system');

INSERT INTO yc_role (id, role_code, role_name, description) VALUES
(1, 'SUPER_ADMIN', '超级管理员', '管理身份、授权和平台配置，至少保留一个有效成员'),
(2, 'DEVELOPER', '平台开发者', '配置数据能力、开发组件和流程'),
(3, 'BUSINESS', '业务配置者', '组合已授权组件并配置业务规则'),
(4, 'OPERATOR', '发布运维者', '管理发布、运行和故障诊断'),
(5, 'VIEWER', '只读查看者', '查看已授权流程及公开运行结果');

INSERT INTO yc_role_permission (role_id, permission_code) SELECT 1, permission_code FROM yc_permission;

INSERT INTO yc_role_permission (role_id, permission_code)
    SELECT 2, permission_code FROM yc_permission WHERE category <> 'system';

INSERT INTO yc_role_permission (role_id, permission_code)
    SELECT 3, permission_code FROM yc_permission WHERE permission_code IN
    ('flow:read', 'flow:create', 'flow:edit', 'flow:validate', 'flow:execute',
     'component:read', 'component:use', 'datasource:use', 'trace:read');

INSERT INTO yc_role_permission (role_id, permission_code)
    SELECT 4, permission_code FROM yc_permission WHERE permission_code IN
    ('flow:read', 'flow:publish', 'flow:deploy', 'flow:execute', 'flow:validate', 'component:read',
     'trace:read', 'trace:internal:read', 'metrics:read', 'job:read', 'job:manage');

INSERT INTO yc_role_permission (role_id, permission_code)
    SELECT 5, permission_code FROM yc_permission WHERE permission_code IN
    ('flow:read', 'component:read', 'trace:read', 'metrics:read');

INSERT INTO yc_menu (id, parent_id, menu_code, menu_name, menu_type, sort_order) VALUES
(100, NULL, 'business', '业务编排', 'DIRECTORY', 10),
(200, NULL, 'development', '能力开发', 'DIRECTORY', 20),
(300, NULL, 'operations', '发布运行', 'DIRECTORY', 30),
(900, NULL, 'system', '系统管理', 'DIRECTORY', 90);

INSERT INTO yc_menu (id, parent_id, menu_code, menu_name, menu_type, component_key, permission_code, sort_order) VALUES
(104, 100, 'business-flows', '业务流程', 'PAGE', 'EngineFlows', 'flow:read', 5),
(102, 100, 'debug', '试跑调试', 'PAGE', 'EngineDebug', 'flow:execute', 20),
(201, 200, 'scripts', '脚本开发', 'PAGE', 'EngineScript', 'script:read', 10),
(204, 200, 'data-operations', '数据操作', 'PAGE', 'EngineDataOperations', 'datasource:read', 18),
(301, 300, 'traces', '执行轨迹', 'PAGE', 'EngineTrace', 'trace:read', 10),
(302, 300, 'metrics', '运行指标', 'PAGE', 'EngineMetrics', 'metrics:read', 20),
(303, 300, 'interaction', '业务接入', 'PAGE', 'EngineInteractionConfig', 'interaction:read', 30),
(901, 900, 'users', '用户管理', 'PAGE', 'SystemUsers', 'system:user:read', 10),
(902, 900, 'roles', '角色管理', 'PAGE', 'SystemRoles', 'system:role:read', 20),
(903, 900, 'menus', '菜单管理', 'PAGE', 'SystemMenus', 'system:menu:read', 30),
(904, 900, 'grants', '资源授权', 'PAGE', 'SystemGrants', 'system:resource:grant', 40),
(905, 900, 'audit', '操作审计', 'PAGE', 'SystemAudit', 'system:audit:read', 50);

INSERT INTO yc_menu (id, parent_id, menu_code, menu_name, menu_type, component_key, permission_code, sort_order)
VALUES (103, 100, 'components', '业务组件', 'PAGE', 'EngineComponents', 'component:read', 30);

INSERT INTO yc_menu (parent_id, menu_code, menu_name, menu_type, permission_code, sort_order)
SELECT CASE category
    WHEN 'flow' THEN 104 WHEN 'component' THEN 103 WHEN 'script' THEN 201
    WHEN 'datasource' THEN 204 WHEN 'trace' THEN 301 WHEN 'metrics' THEN 302
    WHEN 'job' THEN 300 WHEN 'interaction' THEN 303 ELSE 900 END,
    CONCAT('permission:', permission_code), permission_name, 'ACTION', permission_code, 100
FROM yc_permission;

INSERT INTO yc_permission(permission_code, permission_name, category) VALUES
('connection:read', '查看数据连接', 'connection'),
('connection:manage', '配置数据连接', 'connection'),
('connection:use', '绑定数据连接', 'connection'),
('connection:test', '测试数据连接', 'connection'),
('datasource:publish', '发布数据操作', 'datasource');

INSERT INTO yc_role_permission(role_id, permission_code)
SELECT r.id, p.permission_code FROM yc_role r JOIN yc_permission p ON p.category = 'connection' OR p.permission_code = 'datasource:publish'
WHERE r.role_code IN ('SUPER_ADMIN', 'DEVELOPER');

INSERT INTO yc_menu(id, parent_id, menu_code, menu_name, menu_type, component_key, permission_code, sort_order) VALUES
(203, 200, 'connections', '数据连接', 'PAGE', 'EngineConnections', 'connection:read', 15);

INSERT INTO yc_menu(parent_id, menu_code, menu_name, menu_type, permission_code, sort_order)
SELECT CASE WHEN category = 'connection' THEN 203 ELSE 204 END, CONCAT('permission:', permission_code), permission_name, 'ACTION', permission_code, 100
FROM yc_permission WHERE category = 'connection' OR permission_code = 'datasource:publish';

INSERT INTO yc_permission(permission_code, permission_name, category) VALUES
('system:tenant:read', '查看租户', 'system'),
('system:tenant:manage', '管理租户和数据归属', 'system');

INSERT INTO yc_role_permission(role_id, permission_code) VALUES (1, 'system:tenant:read'), (1, 'system:tenant:manage');

INSERT INTO yc_menu(parent_id, menu_code, menu_name, menu_type, component_key, permission_code, sort_order)
VALUES (900, 'tenants', '租户管理', 'PAGE', 'SystemTenants', 'system:tenant:read', 5);

INSERT INTO yc_menu(parent_id, menu_code, menu_name, menu_type, permission_code, sort_order)
VALUES (LAST_INSERT_ID(), 'permission:system:tenant:manage', '管理租户和数据归属', 'ACTION', 'system:tenant:manage', 100);

CREATE TABLE yc_environment_connection (
    environment_code VARCHAR(32) NOT NULL,
    source_connection_id BIGINT NOT NULL,
    target_connection_id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    update_by VARCHAR(128) NOT NULL,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (environment_code, source_connection_id),
    KEY idx_yc_environment_connection_target (environment_code, target_connection_id),
    CONSTRAINT fk_yc_environment_connection_environment FOREIGN KEY (environment_code) REFERENCES yc_environment(environment_code),
    CONSTRAINT fk_yc_environment_connection_source FOREIGN KEY (source_connection_id) REFERENCES yc_connection(id),
    CONSTRAINT fk_yc_environment_connection_target FOREIGN KEY (target_connection_id) REFERENCES yc_connection(id),
    CONSTRAINT fk_yc_environment_connection_tenant FOREIGN KEY (tenant_id) REFERENCES yc_tenant(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_flow_release_package (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    chain_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    compiled_hash VARCHAR(64) NOT NULL,
    dependency_hash CHAR(64) NOT NULL,
    dependency_manifest_json MEDIUMTEXT NOT NULL,
    package_hash CHAR(64) NOT NULL,
    created_by VARCHAR(128) NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_yc_flow_release_package_version (chain_id, version_no),
    UNIQUE KEY uk_yc_flow_release_package_hash (package_hash),
    CONSTRAINT fk_yc_flow_release_package_version FOREIGN KEY (chain_id, version_no)
        REFERENCES yc_flow_version(chain_id, version_no),
    CONSTRAINT chk_yc_flow_release_package_hash CHECK (package_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT chk_yc_flow_release_dependency_hash CHECK (dependency_hash REGEXP '^[0-9a-f]{64}$')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_flow_deployment (
    chain_id BIGINT NOT NULL,
    environment_code VARCHAR(32) NOT NULL,
    version_no INT NOT NULL,
    compiled_hash VARCHAR(64) NOT NULL,
    package_hash CHAR(64) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    deploy_status VARCHAR(16) NOT NULL DEFAULT 'DEPLOYED',
    deployed_by VARCHAR(128) NOT NULL,
    deploy_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (chain_id, environment_code),
    KEY idx_yc_flow_deployment_environment (environment_code, chain_id),
    KEY idx_yc_flow_deployment_package (package_hash),
    CONSTRAINT fk_yc_flow_deployment_chain FOREIGN KEY (chain_id) REFERENCES yc_chain(id),
    CONSTRAINT fk_yc_flow_deployment_environment FOREIGN KEY (environment_code) REFERENCES yc_environment(environment_code),
    CONSTRAINT fk_yc_flow_deployment_version FOREIGN KEY (chain_id, version_no) REFERENCES yc_flow_version(chain_id, version_no),
    CONSTRAINT fk_yc_flow_deployment_package FOREIGN KEY (package_hash) REFERENCES yc_flow_release_package(package_hash),
    CONSTRAINT chk_yc_flow_deployment_revision CHECK (revision > 0),
    CONSTRAINT chk_yc_flow_deployment_status CHECK (deploy_status IN ('DEPLOYED', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE yc_flow_deployment_history (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    chain_id BIGINT NOT NULL,
    environment_code VARCHAR(32) NOT NULL,
    version_no INT NOT NULL,
    compiled_hash VARCHAR(64) NOT NULL,
    package_hash CHAR(64) NOT NULL,
    previous_version_no INT NULL,
    deployed_by VARCHAR(128) NOT NULL,
    deploy_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_yc_flow_deployment_history (chain_id, environment_code, id),
    KEY idx_yc_flow_deployment_history_package (package_hash),
    CONSTRAINT fk_yc_flow_deployment_history_chain FOREIGN KEY (chain_id) REFERENCES yc_chain(id),
    CONSTRAINT fk_yc_flow_deployment_history_environment FOREIGN KEY (environment_code) REFERENCES yc_environment(environment_code),
    CONSTRAINT fk_yc_flow_deployment_history_version FOREIGN KEY (chain_id, version_no) REFERENCES yc_flow_version(chain_id, version_no),
    CONSTRAINT fk_yc_flow_deployment_history_package FOREIGN KEY (package_hash) REFERENCES yc_flow_release_package(package_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO yc_menu (id, parent_id, menu_code, menu_name, menu_type, component_key, permission_code, sort_order)
VALUES (105, 100, 'decision-tables', '决策表', 'PAGE', 'EngineDecisionTables', 'component:read', 35);
