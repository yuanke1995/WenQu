-- 检索评估 P0：运行记录绑定单知识库范围。
-- 评估集已有 scope_kb_id，但旧运行不保存实际检索范围，导致跨库评估无法复现。
ALTER TABLE `c_ai_retrieval_eval_run`
    ADD COLUMN `scope_kb_id` VARCHAR(50) DEFAULT NULL
        COMMENT '本次运行绑定的知识库范围（NULL=全库探索，正式口径以评估集为准）' AFTER `set_version`;

ALTER TABLE `c_ai_retrieval_eval_run`
    ADD KEY `idx_rrun_scope` (`scope_kb_id`, `create_time`);
