-- V9：Run 持久状态机基础设施。
-- 新增统一 Run 表、结构事件日志、快照检查点与通用命令收件箱；
-- 待办卡片表补 owner 归属（run / workflow_run），旧 c_ai_open_run 行一次性迁入 c_ai_run。
-- 本迁移不删除旧表；同一发布内待旧代码退役后再由后续迁移 DROP（不双写、不双读）。

CREATE TABLE IF NOT EXISTS `c_ai_run` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `run_id` varchar(64) NOT NULL COMMENT '运行ID（新流程等于 turnId；历史 openrun 行沿用原 runId）',
    `principal_type` varchar(16) NOT NULL DEFAULT 'user' COMMENT '主体类型: user / api_key / system',
    `principal_id` varchar(64) NOT NULL DEFAULT '' COMMENT '主体ID（uid 或 apiKeyId）；配额按此计',
    `user_id` varchar(64) DEFAULT NULL COMMENT '归属用户（API Key 调用时为代表账号 uid）',
    `api_key_id` varchar(50) DEFAULT NULL COMMENT '发起运行的 API Key；非开放 API 为 NULL',
    `session_id` varchar(50) NOT NULL COMMENT '承载本轮的会话',
    `agent_id` varchar(50) DEFAULT NULL COMMENT '智能体ID',
    `source` varchar(16) NOT NULL DEFAULT 'chat' COMMENT '入口来源: chat / openrun / workflow / schedule / team / goal',
    `status` varchar(16) NOT NULL DEFAULT 'QUEUED' COMMENT '状态: QUEUED/RUNNING/WAITING_HUMAN/SUCCEEDED/FAILED/STOPPED/INTERRUPTED',
    `waiting_kind` varchar(16) DEFAULT NULL COMMENT '等待类型: interaction / child',
    `waiting_ref` varchar(64) DEFAULT NULL COMMENT '等待引用: 待办卡片ID 或 子 runId',
    `parent_run_id` varchar(64) DEFAULT NULL COMMENT '父 Run（子智能体/委派）',
    `idempotency_key` varchar(128) DEFAULT NULL COMMENT '外部幂等键（OpenRun/API）',
    `lease_owner` varchar(190) DEFAULT NULL COMMENT '当前 worker 副本标识',
    `lease_until` datetime DEFAULT NULL COMMENT 'lease 到期时刻（RUNNING 时有效）',
    `fencing_token` bigint NOT NULL DEFAULT '0' COMMENT '围栏令牌：每次抢到 lease 递增',
    `heartbeat_at` datetime DEFAULT NULL COMMENT 'worker 最近心跳时刻',
    `stop_requested_at` datetime DEFAULT NULL COMMENT '用户停止请求时刻',
    `next_seq` bigint NOT NULL DEFAULT '0' COMMENT '下一个 Run 事件序号',
    `error_code` varchar(64) DEFAULT NULL COMMENT '终态错误码',
    `error_message` varchar(500) DEFAULT NULL COMMENT '终态错误说明',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时刻',
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时刻',
    `finish_time` datetime DEFAULT NULL COMMENT '终态时刻',
    `active_session_id` varchar(50) GENERATED ALWAYS AS (CASE WHEN `status` IN ('QUEUED','RUNNING','WAITING_HUMAN') THEN `session_id` ELSE NULL END) STORED COMMENT '活跃会话唯一键（终态为 NULL）',
    PRIMARY KEY (`run_id`),
    UNIQUE KEY `uk_run_active_session` (`active_session_id`),
    UNIQUE KEY `uk_run_idem` (`tenant_id`,`principal_type`,`principal_id`,`idempotency_key`),
    KEY `idx_run_lease` (`status`,`lease_until`),
    KEY `idx_run_principal` (`tenant_id`,`principal_type`,`principal_id`,`status`),
    KEY `idx_run_session` (`session_id`,`create_time`),
    KEY `idx_run_parent` (`parent_run_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='运行记录';

CREATE TABLE IF NOT EXISTS `c_ai_run_event` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `run_id` varchar(64) NOT NULL COMMENT '归属 Run',
    `seq` bigint NOT NULL COMMENT 'Run 内单调序号',
    `event_type` varchar(64) NOT NULL COMMENT '结构事件类型（SSE 事件名或内部事件名）',
    `payload_json` mediumtext COMMENT '事件载荷 JSON',
    `schema_version` int NOT NULL DEFAULT '1' COMMENT '载荷结构版本',
    `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时刻',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_run_event_seq` (`run_id`,`seq`),
    KEY `idx_run_event_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='运行结构事件';

CREATE TABLE IF NOT EXISTS `c_ai_run_snapshot` (
    `id` bigint NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    `run_id` varchar(64) NOT NULL COMMENT '归属 Run',
    `seq` bigint NOT NULL COMMENT '快照对应的 Run 事件序号',
    `snapshot_json` mediumtext NOT NULL COMMENT '快照 JSON（与 /chat/resume 快照字段对齐）',
    `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '生成时刻',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_run_snapshot_seq` (`run_id`,`seq`),
    KEY `idx_run_snapshot_run` (`run_id`,`seq`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='运行快照检查点';

CREATE TABLE IF NOT EXISTS `c_ai_command` (
    `id` varchar(64) NOT NULL COMMENT '命令ID',
    `owner_type` varchar(16) NOT NULL DEFAULT 'run' COMMENT '目标类型: run / workflow_run',
    `owner_id` varchar(64) NOT NULL COMMENT '目标ID（runId 或 workflowRunId）',
    `kind` varchar(16) NOT NULL COMMENT '命令类型: answer / stop / steer / resume',
    `payload_json` text COMMENT '命令载荷 JSON',
    `idempotency_key` varchar(128) DEFAULT NULL COMMENT '幂等键',
    `status` varchar(16) NOT NULL DEFAULT 'PENDING' COMMENT '状态: PENDING/CONSUMED/CANCELLED',
    `created_by` varchar(64) DEFAULT NULL COMMENT '发起人',
    `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时刻',
    `consumed_at` datetime DEFAULT NULL COMMENT '消费时刻',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_command_idem` (`owner_type`,`owner_id`,`kind`,`idempotency_key`),
    KEY `idx_command_owner_status` (`owner_type`,`owner_id`,`status`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='运行命令收件箱';

ALTER TABLE `c_ai_tool_approval`
    ADD COLUMN `owner_type` varchar(16) NOT NULL DEFAULT 'run' COMMENT '待办归属类型: run / workflow_run' AFTER `tenant_id`,
    ADD COLUMN `owner_id` varchar(64) DEFAULT NULL COMMENT '待办归属ID（runId 或 workflowRunId）' AFTER `owner_type`,
    ADD COLUMN `run_id` varchar(64) DEFAULT NULL COMMENT '归属 Run（兼容读写）' AFTER `owner_id`,
    ADD KEY `idx_approval_owner_status` (`owner_type`,`owner_id`,`status`),
    ADD KEY `idx_approval_run` (`run_id`);

UPDATE `c_ai_tool_approval`
SET `run_id` = `turn_id`,
    `owner_id` = COALESCE(`turn_id`, `session_id`)
WHERE `run_id` IS NULL OR `owner_id` IS NULL;

-- 旧开放运行行一次性迁入统一 Run 表：历史终态保留；迁移时仍 running 的统一按 INTERRUPTED 收口
-- （旧挂起上下文只在内存，不跨版本恢复）。不复制运行中上下文，不做双写。
INSERT IGNORE INTO `c_ai_run`
    (`tenant_id`, `run_id`, `principal_type`, `principal_id`, `user_id`, `api_key_id`,
     `session_id`, `agent_id`, `source`, `status`, `idempotency_key`, `error_code`,
     `error_message`, `create_time`, `finish_time`)
SELECT
    `tenant_id`,
    `run_id`,
    CASE WHEN `api_key_id` IS NOT NULL AND `api_key_id` <> '' THEN 'api_key' ELSE 'user' END,
    CASE WHEN `api_key_id` IS NOT NULL AND `api_key_id` <> '' THEN `api_key_id` ELSE `uid` END,
    `uid`,
    `api_key_id`,
    `session_id`,
    `agent_id`,
    'openrun',
    CASE `status`
        WHEN 'succeeded' THEN 'SUCCEEDED'
        WHEN 'failed' THEN 'FAILED'
        WHEN 'stopped' THEN 'STOPPED'
        WHEN 'interrupted' THEN 'INTERRUPTED'
        ELSE 'INTERRUPTED'
    END,
    `idempotency_key`,
    `error_code`,
    `error_message`,
    `create_time`,
    `finish_time`
FROM `c_ai_open_run`;
