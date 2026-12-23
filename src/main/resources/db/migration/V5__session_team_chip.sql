-- V5：团队开关来源：区分显式开启（/team、面板，输入框展示团队 chip）与聊天意图门静默开启（不展示 chip）。
-- 存量已开启会话按静默开启对待（不展示 chip）；之后显式开启会写回 1。
ALTER TABLE `c_ai_session`
    ADD COLUMN `team_chip` int NOT NULL DEFAULT '0' COMMENT '团队开启时是否在输入框展示团队 chip：1=显式开启展示；0=聊天意图静默开启不展示';
