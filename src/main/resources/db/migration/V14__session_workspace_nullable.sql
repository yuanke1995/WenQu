-- 临时子会话不挂工作区：workspace_id 允许为空（历史基线误写 NOT NULL，与创建逻辑注释口径对齐）
ALTER TABLE `c_ai_session` MODIFY COLUMN `workspace_id` varchar(64) DEFAULT NULL COMMENT '所属工作区（c_ai_workspace.id；临时子会话为空）';
