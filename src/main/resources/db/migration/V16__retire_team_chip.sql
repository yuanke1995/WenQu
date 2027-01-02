-- V16：输入框团队 chip 退役（开启团队不再在输入框出 chip，状态统一看团队面板/任务条）。
ALTER TABLE `c_ai_session`
    DROP COLUMN `team_chip`;
