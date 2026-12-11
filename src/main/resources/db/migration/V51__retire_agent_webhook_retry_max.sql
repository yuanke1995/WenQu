-- 轮终回调重试参数退役（2026-12-11）：重试固定 4 次、每次间隔 60s，
-- 固化在 AgentWebhookService.RETRY_MAX / RETRY_INTERVAL_MS，改行为需改代码发版。
-- 设置页已无该字段；存量行留着就是 driftReport 不报的孤儿配置，随本线一并删除。
DELETE FROM `c_ai_config` WHERE `config_key` = 'agentWebhook.retryMax';
DELETE FROM `c_ai_user_config` WHERE `config_key` = 'agentWebhook.retryMax';
