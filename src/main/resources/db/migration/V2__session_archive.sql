-- V2：会话归档（个人设置「归档管理」）
-- archived=1 的会话不进会话主列表（SessionListQuery 过滤），到个人设置「归档管理」找回；
-- 永久删除复用物理清理链路（purgeByIds），归档本身非破坏态（deleted 保持 0）。
-- 自动归档是个人偏好（非系统设置项）：开关与不活跃天数落 c_ai_user 两列，走 /user/preference 读写，
-- 调度逐用户读列执行；不进 config-schema 管理端设置页。
ALTER TABLE `c_ai_session`
    ADD COLUMN `archived` int DEFAULT '0' COMMENT '是否已归档: 0=否, 1=是（归档后不进会话主列表，到个人设置「归档管理」找回）' AFTER `deleted`,
    ADD COLUMN `archived_time` datetime DEFAULT NULL COMMENT '归档时间（恢复时清空；NULL=未归档）' AFTER `archived`,
    ADD INDEX `idx_archived_user` (`archived`,`user_id`,`update_time` DESC);

ALTER TABLE `c_ai_user`
    ADD COLUMN `auto_archive_enabled` int DEFAULT '0' COMMENT '会话自动归档开关（个人偏好）: 1=开, 0=关' AFTER `memory_enabled`,
    ADD COLUMN `auto_archive_days` int DEFAULT '7' COMMENT '会话自动归档的不活跃天数（个人偏好，可选 3/7/15/30）' AFTER `auto_archive_enabled`;
