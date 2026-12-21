-- 检索评估 P3-5：标签治理月度扫描报告。
CREATE TABLE IF NOT EXISTS `c_ai_retrieval_eval_governance` (
    `tenant_id`         VARCHAR(32)   NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id`                VARCHAR(50)   NOT NULL COMMENT '主键ID',
    `scope_kb_id`       VARCHAR(50)   DEFAULT NULL COMMENT '扫描范围（NULL=全部评估集）',
    `status`            VARCHAR(20)   NOT NULL DEFAULT 'done' COMMENT 'done/empty/error',
    `item_count`        INT           DEFAULT 0 COMMENT '待处理项总数',
    `stale_count`       INT           DEFAULT 0 COMMENT '失效 gold 数',
    `unverified_count`  INT           DEFAULT 0 COMMENT '弱监督未确认数',
    `false_answer_count` INT          DEFAULT 0 COMMENT '无答案误答高频数',
    `report_json`       MEDIUMTEXT    DEFAULT NULL COMMENT '完整报告（按范围/评估集分组的清单）',
    `created_by`        VARCHAR(64)   DEFAULT NULL COMMENT '触发人 uid',
    `create_time`       DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_rgov_created` (`create_time`),
    KEY `idx_rgov_scope` (`scope_kb_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='检索评估标签治理报告';
