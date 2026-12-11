-- 计价/配额退役（2026-12-11）：站内「费用估算 + 用量配额」整体下线。
-- 原因：费用由 tokens × 自填单价现算，单价本就靠人工估算、token 口径也不准，
-- 算出来的钱不可信；配额闸（c_ai_quota）因此也没有可靠依据，一并退役。
-- 保留：c_ai_usage_log（token 台账），API Key 用量、目标轮次记账、个人用量统计仍依赖它。
--
-- 1) 配额规则表整体删除
DROP TABLE IF EXISTS `c_ai_quota`;
-- 2) 模型单价两列删除（费用报表唯一的金额输入）
ALTER TABLE `c_ai_model` DROP COLUMN `input_price`;
ALTER TABLE `c_ai_model` DROP COLUMN `output_price`;
-- 3) 权限目录里的配额授权点（端点已删，留着只会在权限页裸出一个无主的授权点）
DELETE FROM `c_ai_role_permission` WHERE `permission_code` IN ('quota:read', 'quota:manage');
DELETE FROM `c_ai_permission` WHERE `code` IN ('quota:read', 'quota:manage');
