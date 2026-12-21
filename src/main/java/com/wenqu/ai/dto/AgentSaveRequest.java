package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.LinkedHashMap;
import java.util.Map;

/** 智能体新建/编辑请求：按字段名收集出现过的键，保留「传才改 / 显式 null 恢复继承」语义。 */
@Schema(description = "智能体新建/编辑请求（按字段名收集出现过的键，保留「传才改 / 显式 null 恢复继承」语义）")
public class AgentSaveRequest {

    private final Map<String, Object> values = new LinkedHashMap<>();

    public void setName(Object v) { values.put("name", v); }

    public void setDescription(Object v) { values.put("description", v); }

    public void setIcon(Object v) { values.put("icon", v); }

    public void setSystemPrompt(Object v) { values.put("systemPrompt", v); }

    public void setKnowledgeScope(Object v) { values.put("knowledgeScope", v); }

    public void setKnowledgeBaseIds(Object v) { values.put("knowledgeBaseIds", v); }

    public void setKnowledgeTags(Object v) { values.put("knowledgeTags", v); }

    public void setKnowledgeFilter(Object v) { values.put("knowledgeFilter", v); }

    public void setKnowledgeDisabled(Object v) { values.put("knowledgeDisabled", v); }

    public void setToolKnowledge(Object v) { values.put("toolKnowledge", v); }

    public void setToolBuiltin(Object v) { values.put("toolBuiltin", v); }

    public void setToolSkill(Object v) { values.put("toolSkill", v); }

    public void setToolArtifact(Object v) { values.put("toolArtifact", v); }

    public void setToolMcp(Object v) { values.put("toolMcp", v); }

    public void setToolBrowser(Object v) { values.put("toolBrowser", v); }

    public void setToolWebsearch(Object v) { values.put("toolWebsearch", v); }

    public void setToolHttp(Object v) { values.put("toolHttp", v); }

    public void setHttpTools(Object v) { values.put("httpTools", v); }

    public void setCallbackUrl(Object v) { values.put("callbackUrl", v); }

    public void setCallbackSecret(Object v) { values.put("callbackSecret", v); }

    public void setMemoryMode(Object v) { values.put("memoryMode", v); }

    public void setToolApprovalMode(Object v) { values.put("toolApprovalMode", v); }

    public void setPermissionPreset(Object v) { values.put("permissionPreset", v); }

    public void setToolDeny(Object v) { values.put("toolDeny", v); }

    public void setSkills(Object v) { values.put("skills", v); }

    public void setMcps(Object v) { values.put("mcps", v); }

    public void setBuiltinTools(Object v) { values.put("builtinTools", v); }

    public void setIsSubagent(Object v) { values.put("isSubagent", v); }

    public void setSubAgentIds(Object v) { values.put("subAgentIds", v); }

    public void setIsDefault(Object v) { values.put("isDefault", v); }

    public void setDisabled(Object v) { values.put("disabled", v); }

    public void setQueryParams(Object v) { values.put("queryParams", v); }

    public void setToolWorkflow(Object v) { values.put("toolWorkflow", v); }

    public void setWorkflowTools(Object v) { values.put("workflowTools", v); }

    public void setGoalEnabled(Object v) { values.put("goalEnabled", v); }

    public void setMaxToolSteps(Object v) { values.put("maxToolSteps", v); }

    /** 还原为服务层 Map（只含请求中出现过的键）。 */
    public Map<String, Object> toMap() {
        return new LinkedHashMap<>(values);
    }
}
