-- 外部回调（轮终回调完整版）：订阅实体 + 投递表 outbox/租约/统计列。
-- 老 c_ai_agent.callback_url / callback_secret 两字段整列退役，统一由回调订阅表承载。

CREATE TABLE IF NOT EXISTS `c_ai_webhook_subscription` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID（随 c_ai_agent 行级过滤）',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `uid` varchar(64) NOT NULL COMMENT '归属人（智能体主人）',
    `agent_id` varchar(50) NOT NULL COMMENT '所属智能体ID',
    `name` varchar(100) NOT NULL COMMENT '订阅名称',
    `url` varchar(512) NOT NULL COMMENT '回调地址（保存期 scheme+SSRF 校验）',
    `secret` varchar(1024) DEFAULT NULL COMMENT '当前签名密钥（JWE 密文，只写不读）',
    `secret_prev` varchar(1024) DEFAULT NULL COMMENT '轮换前上一把密钥（JWE 密文，双签过渡用）',
    `secret_prev_expire` datetime DEFAULT NULL COMMENT '旧密钥失效时刻（轮换后 24h）',
    `secret_updated_at` datetime DEFAULT NULL COMMENT '密钥最近更新时间',
    `events` varchar(1000) NOT NULL COMMENT '订阅事件名 JSON 数组',
    `filters` varchar(1000) DEFAULT NULL COMMENT '来源范围 JSON：{"sources":["scheduled","workflow","team","share"]}',
    `custom_headers` varchar(2000) DEFAULT NULL COMMENT '自定义请求头 JSON（值 JWE 加密，只写不读）',
    `enabled` int NOT NULL DEFAULT '1' COMMENT '启用开关：1=启 0=关',
    `status` varchar(16) NOT NULL DEFAULT 'active' COMMENT 'active / paused',
    `paused_reason` varchar(200) DEFAULT NULL COMMENT '暂停原因',
    `consecutive_failures` int NOT NULL DEFAULT '0' COMMENT '连续失败次数（成功清零，达阈值自动暂停）',
    `last_success_at` datetime DEFAULT NULL COMMENT '最近送达时刻',
    `last_failure_at` datetime DEFAULT NULL COMMENT '最近失败时刻',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` datetime DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_whs_agent` (`agent_id`),
    KEY `idx_whs_uid` (`uid`, `create_time`),
    KEY `idx_whs_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='外部回调订阅';

ALTER TABLE `c_ai_webhook_delivery`
    ADD COLUMN `subscription_id` varchar(50) DEFAULT NULL COMMENT '所属订阅（fan-out 后每订阅一行）' AFTER `agent_id`,
    ADD COLUMN `event_id` varchar(64) DEFAULT NULL COMMENT '事件 id（跨重试不变的幂等键）' AFTER `event`,
    ADD COLUMN `duration_ms` int DEFAULT NULL COMMENT '最近一次投递耗时（毫秒）' AFTER `last_status`,
    ADD COLUMN `response_body` varchar(1000) DEFAULT NULL COMMENT '最近一次响应体片段（排障用）',
    ADD COLUMN `lease_until` datetime DEFAULT NULL COMMENT 'worker 抢占租约到期时刻（崩溃回收）',
    ADD COLUMN `claimed_by` varchar(64) DEFAULT NULL COMMENT '抢占 worker 标识',
    ADD COLUMN `last_attempt_at` datetime DEFAULT NULL COMMENT '最近一次尝试时刻';

-- 老轮终回调两字段整体退役（V1 基线建列、本迁移删除；不在新表里保留兼容分支）
ALTER TABLE `c_ai_agent`
    DROP COLUMN `callback_url`,
    DROP COLUMN `callback_secret`;

-- 唯一键带 subscription_id，支持一个智能体挂多个宿主订阅
ALTER TABLE `c_ai_webhook_delivery`
    DROP INDEX `uk_wh_turn_event`,
    DROP INDEX `uk_wh_run_id`,
    ADD UNIQUE KEY `uk_wh_sub_turn_event` (`subscription_id`, `turn_id`, `event`),
    ADD UNIQUE KEY `uk_wh_sub_run` (`subscription_id`, `run_id`),
    ADD KEY `idx_whd_sub_time` (`subscription_id`, `create_time`);
