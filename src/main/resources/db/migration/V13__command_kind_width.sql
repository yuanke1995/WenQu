-- 通用命令类型扩展：工作流审批/子 Run 唤醒等长类型名
ALTER TABLE `c_ai_command` MODIFY COLUMN `kind` varchar(32) NOT NULL COMMENT '命令类型: answer / stop / steer / resume / workflow_approval / child_resume';
