-- V18：输入框 $ 点名技能随用户消息落库（与 @ 引用 / # 历史引用同口径）。
-- 此前 skills 只在请求体里带给模型，c_ai_message 没有这一列：刷新/切会话后用户气泡看不到
-- 这一轮点了哪几把技能，重新生成/编辑重发也带不出来。补一列 JSON 数组（技能名列表）。
ALTER TABLE `c_ai_message`
    ADD COLUMN `skills` text COMMENT '$ 点名技能 (JSON数组字符串: ["技能名"])；用户消息常驻标注，刷新/历史回显均保留' AFTER `history_refs`;
