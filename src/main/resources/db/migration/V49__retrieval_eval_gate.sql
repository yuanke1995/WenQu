-- 检索评估 P3-3：运行结束时计算质量门禁，支持人工豁免。
-- 门禁只判定与留痕，不改写线上参数（灰度应用已退役）。
ALTER TABLE `c_ai_retrieval_eval_run`
    ADD COLUMN `gate_status` VARCHAR(20) DEFAULT NULL
        COMMENT '门禁状态: pass/warn/blocked/insufficient/exempted' AFTER `warning`,
    ADD COLUMN `gate_json` TEXT DEFAULT NULL
        COMMENT '门禁判定快照（阈值、指标差、原因、基线运行）' AFTER `gate_status`,
    ADD COLUMN `gate_exempt_by` VARCHAR(64) DEFAULT NULL
        COMMENT '人工豁免人 uid' AFTER `gate_json`,
    ADD COLUMN `gate_exempt_reason` VARCHAR(500) DEFAULT NULL
        COMMENT '人工豁免原因' AFTER `gate_exempt_by`,
    ADD COLUMN `gate_exempt_at` DATETIME DEFAULT NULL
        COMMENT '人工豁免时间' AFTER `gate_exempt_reason`;

ALTER TABLE `c_ai_retrieval_eval_run`
    ADD KEY `idx_rrun_gate` (`gate_status`, `create_time`);
