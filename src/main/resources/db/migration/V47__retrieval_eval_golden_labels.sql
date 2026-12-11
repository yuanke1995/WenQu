-- 检索评估 P1：黄金集与样本标签。
-- 旧用例保留 expectedKnowledgeIds 作为 gold，统一标为待人工确认；
-- 新字段全部可空/有默认值，保证旧数据平滑迁移。

ALTER TABLE `c_ai_retrieval_eval_case`
    ADD COLUMN `answerability` VARCHAR(40) DEFAULT 'answerable_in_scope'
        COMMENT '题目类型: answerable_in_scope/unanswerable_in_scope/out_of_scope/permission_denied/false_premise' AFTER `question`,
    ADD COLUMN `expected_action` VARCHAR(40) DEFAULT 'answer'
        COMMENT '期望行为: answer/abstain/route/deny/correct_premise' AFTER `answerability`,
    ADD COLUMN `gold_facts` TEXT DEFAULT NULL
        COMMENT '必须出现的事实点（JSON数组）' AFTER `expected_doc_ids`,
    ADD COLUMN `qrels_json` TEXT DEFAULT NULL
        COMMENT '相关性判断（JSON数组：knowledgeId/relevance/role）' AFTER `gold_facts`,
    ADD COLUMN `viewer_policy` VARCHAR(80) DEFAULT 'normal_user_non_admin'
        COMMENT '评估视角: normal_user_non_admin/admin_all/custom' AFTER `qrels_json`,
    ADD COLUMN `needs_review` INT DEFAULT 1
        COMMENT '1=待人工确认 0=已确认进入黄金集' AFTER `viewer_policy`,
    ADD COLUMN `reviewed_by` VARCHAR(64) DEFAULT NULL
        COMMENT '确认人 uid' AFTER `needs_review`,
    ADD COLUMN `reviewed_at` DATETIME DEFAULT NULL
        COMMENT '确认时间' AFTER `reviewed_by`;

UPDATE `c_ai_retrieval_eval_case`
SET `answerability` = 'answerable_in_scope',
    `expected_action` = 'answer',
    `viewer_policy` = 'normal_user_non_admin',
    `needs_review` = 1
WHERE `answerability` IS NULL OR `answerability` = '';

UPDATE `c_ai_retrieval_eval_case`
SET `qrels_json` = (
    SELECT JSON_ARRAY()
)
WHERE `qrels_json` IS NULL;

ALTER TABLE `c_ai_retrieval_eval_result`
    ADD COLUMN `answerability` VARCHAR(40) DEFAULT NULL
        COMMENT '运行时题目标签快照' AFTER `question`,
    ADD COLUMN `expected_action` VARCHAR(40) DEFAULT NULL
        COMMENT '运行时期望行为快照' AFTER `answerability`,
    ADD COLUMN `qrels_json` TEXT DEFAULT NULL
        COMMENT '运行时qrels快照' AFTER `expected_action`;
