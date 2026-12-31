-- V15：配额体系
-- 覆盖策略表 + 计数行表（设计见 design/plans/配额与限流体系详细设计.md §6）

CREATE TABLE IF NOT EXISTS `c_ai_quota_policy` (
    `id` varchar(36) NOT NULL COMMENT '主键',
    `tenant_id` varchar(64) NOT NULL COMMENT '租户ID',
    `subject_type` varchar(16) NOT NULL COMMENT '主体类型: tenant / user / api_key / share',
    `subject_id` varchar(128) NOT NULL COMMENT '主体ID（tenant 级为租户ID）',
    `dimension` varchar(48) NOT NULL COMMENT '配额维度（rate.chat / concurrency.run / suspended.run）',
    `limit_value` int NOT NULL COMMENT '上限；0=不限',
    `window_seconds` int DEFAULT NULL COMMENT '速率窗口（秒）；NULL=平台默认',
    `updated_by` varchar(64) DEFAULT NULL COMMENT '最近操作人',
    `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时刻',
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时刻',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_quota_policy` (`tenant_id`,`subject_type`,`subject_id`,`dimension`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='配额覆盖策略';

CREATE TABLE IF NOT EXISTS `c_ai_quota_counter` (
    `tenant_id` varchar(64) NOT NULL COMMENT '租户ID',
    `subject_type` varchar(16) NOT NULL COMMENT '主体类型: tenant / user / api_key / share / system / parent_run',
    `subject_id` varchar(128) NOT NULL COMMENT '主体ID',
    `dimension` varchar(48) NOT NULL COMMENT '配额维度: concurrency.run / concurrency.child / suspended.run',
    `used` int NOT NULL DEFAULT '0' COMMENT '已占用数量',
    `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时刻',
    PRIMARY KEY (`tenant_id`,`subject_type`,`subject_id`,`dimension`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='配额计数';
