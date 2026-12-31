-- V8：人在回路等待与整轮机器预算的时间限制整体退役。
-- 三张卡（工具审批/提问/计划）的等待窗口、整轮机器耗时上限均不再设限：
-- 待办挂起时跟随循环退出并归还线程，由裁决/停止事件唤醒；配置键从 schema 与种子表移除，存量行一并清理。
-- 工作流人工审核节点的 timeoutSeconds 是节点 DSL 配置，不在 c_ai_config 中（读侧忽略旧值）。

DELETE FROM `c_ai_config`
WHERE `config_key` IN (
    'chat.sseTimeoutMs',
    'chat.approvalTimeoutMs',
    'chat.askTimeoutMs',
    'chat.planTimeoutMs'
);
