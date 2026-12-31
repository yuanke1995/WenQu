-- 工作流人工审核记录归入通用 Interaction 的 workflow_run owner
UPDATE `c_ai_tool_approval`
SET `owner_type` = 'workflow_run',
    `owner_id` = `session_id`,
    `run_id` = NULL
WHERE `tool_name` LIKE 'workflow:%'
  AND (`owner_type` <> 'workflow_run' OR `owner_id` <> `session_id`);
