-- V10：给 Run 事件/快照/命令表补 tenant_id，与全局租户拦截器写入口径对齐。

ALTER TABLE `c_ai_run_event`
    ADD COLUMN `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID' AFTER `id`;

ALTER TABLE `c_ai_run_snapshot`
    ADD COLUMN `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID' AFTER `id`;

ALTER TABLE `c_ai_command`
    ADD COLUMN `tenant_id` varchar(32) NOT NULL DEFAULT 'default' COMMENT '租户ID' AFTER `id`;
