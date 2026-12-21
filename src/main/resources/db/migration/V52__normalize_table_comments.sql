-- 表注释与缺失列注释规范化（2026-12-21）
-- 统一口径：只写简洁的业务名称，不写解释文案、AI 前缀、批次号与历史取代说明；
-- 同时补齐基线以来遗漏的列注释。
-- V1 等建表脚本已同步改写（空库一致），本迁移负责把存量库的元数据补齐。

ALTER TABLE `c_ai_agent` COMMENT = '智能体';

ALTER TABLE `c_ai_agent_binding` COMMENT = '智能体能力绑定';

ALTER TABLE `c_ai_agent_eval_case`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    MODIFY COLUMN `update_time` DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    COMMENT = '智能体评测用例';

ALTER TABLE `c_ai_agent_eval_result`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    COMMENT = '智能体评测结果';

ALTER TABLE `c_ai_agent_eval_run`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    COMMENT = '智能体评测运行';

ALTER TABLE `c_ai_agent_eval_suite`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    MODIFY COLUMN `update_time` DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    COMMENT = '智能体评测套件';

ALTER TABLE `c_ai_agent_share` COMMENT = '智能体公开分享';

ALTER TABLE `c_ai_agent_version` COMMENT = '智能体版本快照';

ALTER TABLE `c_ai_announcement` COMMENT = '平台公告';

ALTER TABLE `c_ai_announcement_read` COMMENT = '平台公告已读记录';

ALTER TABLE `c_ai_api` COMMENT = '接口';

ALTER TABLE `c_ai_api_key` COMMENT = '开放 API 密钥';

ALTER TABLE `c_ai_artifact` COMMENT = '产物';

ALTER TABLE `c_ai_audit_event` COMMENT = '审计事件';

ALTER TABLE `c_ai_config` COMMENT = '平台全局配置';

ALTER TABLE `c_ai_credential` COMMENT = '工作流凭据';

ALTER TABLE `c_ai_department` COMMENT = '部门';

ALTER TABLE `c_ai_document` COMMENT = '文档';

ALTER TABLE `c_ai_document_version` COMMENT = '文档版本快照';

ALTER TABLE `c_ai_executor`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    COMMENT = '本机执行器';

ALTER TABLE `c_ai_executor_audit`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '记录时刻',
    COMMENT = '执行器审计';

ALTER TABLE `c_ai_goal` COMMENT = '目标';

ALTER TABLE `c_ai_goal_evidence` COMMENT = '目标证据';

ALTER TABLE `c_ai_goal_round` COMMENT = '目标轮次';

ALTER TABLE `c_ai_graph_entity` COMMENT = '知识图谱实体';

ALTER TABLE `c_ai_graph_extract` COMMENT = '知识图谱抽取记录';

ALTER TABLE `c_ai_graph_triple` COMMENT = '知识图谱三元组';

ALTER TABLE `c_ai_group_member` COMMENT = '组成员';

ALTER TABLE `c_ai_group_role_mapping` COMMENT = '组角色映射';

ALTER TABLE `c_ai_identity_provider` COMMENT = '身份认证源';

ALTER TABLE `c_ai_image_desc` COMMENT = '图片描述缓存';

ALTER TABLE `c_ai_kb_feedback` COMMENT = '知识库引用反馈';

ALTER TABLE `c_ai_knowledge` COMMENT = '知识块';

ALTER TABLE `c_ai_knowledge_base` COMMENT = '知识库';

ALTER TABLE `c_ai_knowledge_child` COMMENT = '知识子块索引';

ALTER TABLE `c_ai_knowledge_qa` COMMENT = '知识块问答对索引';

ALTER TABLE `c_ai_mail_delivery` COMMENT = '邮件投递记录';

ALTER TABLE `c_ai_market_install` COMMENT = '市场安装记录';

ALTER TABLE `c_ai_market_install_log` COMMENT = '市场安装流水';

ALTER TABLE `c_ai_market_item` COMMENT = '市场物品';

ALTER TABLE `c_ai_market_version` COMMENT = '市场版本';

ALTER TABLE `c_ai_mcp_call_log` COMMENT = 'MCP 调用日志';

ALTER TABLE `c_ai_menu` COMMENT = '菜单';

ALTER TABLE `c_ai_menu_api` COMMENT = '菜单接口关联';

ALTER TABLE `c_ai_message` COMMENT = '消息';

ALTER TABLE `c_ai_model` COMMENT = '模型';

ALTER TABLE `c_ai_notification` COMMENT = '站内通知';

ALTER TABLE `c_ai_open_run`
    MODIFY COLUMN `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    MODIFY COLUMN `finish_time` DATETIME     DEFAULT NULL COMMENT '结束时刻（NULL=仍在运行）',
    COMMENT = '开放运行记录';

ALTER TABLE `c_ai_openapi_call_stat` COMMENT = '开放 API 调用统计';

ALTER TABLE `c_ai_ops_checkup_report` COMMENT = '系统巡检报告';

ALTER TABLE `c_ai_parse_task` COMMENT = '文档解析任务';

ALTER TABLE `c_ai_permission` COMMENT = '授权点';

ALTER TABLE `c_ai_project` COMMENT = '工作区';

ALTER TABLE `c_ai_project_item`
    MODIFY COLUMN `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    MODIFY COLUMN `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    COMMENT = '工作区事项';

ALTER TABLE `c_ai_project_root`
    MODIFY COLUMN `create_time` DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    COMMENT = '工作区源文件夹';

ALTER TABLE `c_ai_provider` COMMENT = '模型供应商';

ALTER TABLE `c_ai_qa_feedback` COMMENT = '问答反馈';

ALTER TABLE `c_ai_qa_log` COMMENT = '问答日志';

ALTER TABLE `c_ai_retrieval_eval_case`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    MODIFY COLUMN `update_time` DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    COMMENT = '检索评估用例';

ALTER TABLE `c_ai_retrieval_eval_governance`
    MODIFY COLUMN `create_time` DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    COMMENT = '检索评估标签治理报告';

ALTER TABLE `c_ai_retrieval_eval_result`
    MODIFY COLUMN `create_time` DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    COMMENT = '检索评估结果';

ALTER TABLE `c_ai_retrieval_eval_run`
    MODIFY COLUMN `create_time` DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    COMMENT = '检索评估运行';

ALTER TABLE `c_ai_retrieval_eval_set`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    MODIFY COLUMN `update_time` DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    COMMENT = '检索评估集';

ALTER TABLE `c_ai_role` COMMENT = '角色';

ALTER TABLE `c_ai_role_data_scope` COMMENT = '角色数据范围';

ALTER TABLE `c_ai_role_menu` COMMENT = '角色菜单关联';

ALTER TABLE `c_ai_role_permission` COMMENT = '角色授权点关联';

ALTER TABLE `c_ai_schedule_run` COMMENT = '定时任务执行日志';

ALTER TABLE `c_ai_scheduled_job`
    MODIFY COLUMN `timezone` VARCHAR(64)   NOT NULL DEFAULT 'Asia/Shanghai' COMMENT '时区（cron 与 next_run_at 按它计算）',
    COMMENT = '定时任务';

ALTER TABLE `c_ai_scheduled_run` COMMENT = '定时任务执行记录';

ALTER TABLE `c_ai_service_account` COMMENT = '服务账号';

ALTER TABLE `c_ai_session` COMMENT = '会话';

ALTER TABLE `c_ai_session_event` COMMENT = '会话事件';

ALTER TABLE `c_ai_session_share`
    MODIFY COLUMN `update_time` DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    COMMENT = '会话分享';

ALTER TABLE `c_ai_steer_item`
    MODIFY COLUMN `created_at` datetime(3)  DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    MODIFY COLUMN `updated_at` datetime(3)  DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    COMMENT = '插话待发队列';

ALTER TABLE `c_ai_sync_job_log` COMMENT = '身份同步日志';

ALTER TABLE `c_ai_team_store`
    MODIFY COLUMN `updated_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    COMMENT = '团队存储';

ALTER TABLE `c_ai_team_task_event`
    MODIFY COLUMN `id` BIGINT       NOT NULL AUTO_INCREMENT COMMENT '事件ID（自增）',
    MODIFY COLUMN `created_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    COMMENT = '团队任务事件';

ALTER TABLE `c_ai_tenant`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    MODIFY COLUMN `update_time` DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    COMMENT = '租户';

ALTER TABLE `c_ai_tenant_invite` COMMENT = '租户邀请';

ALTER TABLE `c_ai_tenant_open_invite`
    MODIFY COLUMN `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    COMMENT = '租户邀请开通';

ALTER TABLE `c_ai_tenant_request`
    MODIFY COLUMN `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    MODIFY COLUMN `update_time` DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    COMMENT = '租户开通申请';

ALTER TABLE `c_ai_tool_approval` COMMENT = '工具审批记录';

ALTER TABLE `c_ai_trace_sample` COMMENT = 'Trace 采样';

ALTER TABLE `c_ai_usage_log` COMMENT = '推理用量日志';

ALTER TABLE `c_ai_user` COMMENT = '用户';

ALTER TABLE `c_ai_user_config` COMMENT = '个人配置覆盖';

ALTER TABLE `c_ai_user_identity` COMMENT = '用户外部身份';

ALTER TABLE `c_ai_user_mcp` COMMENT = '个人 MCP 服务';

ALTER TABLE `c_ai_user_model_think` COMMENT = '用户模型思考档位';

ALTER TABLE `c_ai_user_role` COMMENT = '用户角色关联';

ALTER TABLE `c_ai_webhook_delivery` COMMENT = 'Webhook 投递记录';

ALTER TABLE `c_ai_webpush_subscription` COMMENT = 'Web Push 订阅';

ALTER TABLE `c_ai_workflow` COMMENT = '工作流';

ALTER TABLE `c_ai_workflow_run` COMMENT = '工作流运行记录';

ALTER TABLE `c_ai_workflow_version` COMMENT = '工作流版本';
