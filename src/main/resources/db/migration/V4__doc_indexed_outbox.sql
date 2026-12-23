-- V4：文档解析完成事件（kb.docIndexed）持久化 outbox。
-- 解析收口与出站事件同事务落行，提交后即时投递；失败或进程中断由周期任务补投，避免事件永久丢失。
CREATE TABLE IF NOT EXISTS `c_ai_doc_indexed_outbox` (
    `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID',
    `id` varchar(50) NOT NULL COMMENT '主键ID',
    `doc_id` varchar(50) NOT NULL COMMENT '文档ID',
    `kb_id` varchar(50) DEFAULT NULL COMMENT '知识库ID',
    `doc_title` varchar(512) DEFAULT NULL COMMENT '文档名',
    `uid` varchar(64) DEFAULT NULL COMMENT '文档归属人',
    `status` varchar(16) NOT NULL DEFAULT 'pending' COMMENT 'pending=待投递 done=已投递 failed=重试耗尽',
    `attempts` int NOT NULL DEFAULT '0' COMMENT '已尝试次数',
    `next_retry_at` datetime NOT NULL COMMENT '下次重试时间',
    `last_error` varchar(500) DEFAULT NULL COMMENT '最近失败原因',
    `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `finish_time` datetime DEFAULT NULL COMMENT '终态时间',
    PRIMARY KEY (`id`),
    KEY `idx_doc_outbox_due` (`status`,`next_retry_at`),
    KEY `idx_doc_outbox_doc` (`doc_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文档解析完成事件出站表（kb.docIndexed）';
