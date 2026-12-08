-- 采样参数治理（2026-12-08）：问渠不再下发任何温度。
-- 隐藏的全局默认 chat.temperature（0.3）退役——聊天主/辅链、检索改写、引用自检、评测、
-- GraphRAG 抽取与工作流 LLM 节点都不再读它；存量工作流 DSL 里已写入的 temperature 读取时忽略。
DELETE FROM `c_ai_config` WHERE `config_key` = 'chat.temperature';
DELETE FROM `c_ai_user_config` WHERE `config_key` = 'chat.temperature';

-- 单模型备注：可存可同步但没有任何编辑入口（死配置），随本线删除。
-- SchemaMigrator 已把 c_ai_model.remark 登记进 RETIRED_COLUMNS，防止 V1 基线把它补回来。
ALTER TABLE `c_ai_model` DROP COLUMN `remark`;
