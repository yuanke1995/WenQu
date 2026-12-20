package com.wenqu.ai.vo.agent;

import com.wenqu.ai.model.Agent;

import java.time.LocalDateTime;

/**
 * 智能体视图（列表 / 详情 / 创建 / 编辑 / 回滚返回共用）。
 * <p>字段与 {@link Agent} 对外序列化保持一致：{@code callbackSecret} 密文按实体约定不外泄
 * （实体 getter 带 {@code @JsonIgnore}），这里只保留 {@code callbackSecretSet} 徽标位。
 */
public record AgentVo(
        String id,
        String name,
        String icon,
        String description,
        String systemPrompt,
        String knowledgeScope,
        String knowledgeBaseIds,
        String knowledgeTags,
        String knowledgeFilter,
        Integer knowledgeDisabled,
        Integer isBuiltin,
        Integer toolKnowledge,
        Integer toolBuiltin,
        Integer toolSkill,
        Integer toolArtifact,
        Integer toolMcp,
        Integer toolBrowser,
        Integer toolWebsearch,
        Integer toolHttp,
        Integer toolWorkflow,
        Integer memoryMode,
        Integer goalEnabled,
        String toolApprovalMode,
        String permissionPreset,
        String toolDeny,
        Integer maxToolSteps,
        String skills,
        String mcps,
        String builtinTools,
        String httpTools,
        String workflowTools,
        String callbackUrl,
        boolean callbackSecretSet,
        Integer isSubagent,
        String subAgentIds,
        Integer isDefault,
        Integer disabled,
        String createdBy,
        Integer manageable,
        Integer published,
        String queryParams,
        LocalDateTime createTime,
        LocalDateTime updateTime) {

    /** 从实体映射为响应视图。 */
    public static AgentVo from(Agent a) {
        if (a == null) return null;
        return new AgentVo(
                a.getId(),
                a.getName(),
                a.getIcon(),
                a.getDescription(),
                a.getSystemPrompt(),
                a.getKnowledgeScope(),
                a.getKnowledgeBaseIds(),
                a.getKnowledgeTags(),
                a.getKnowledgeFilter(),
                a.getKnowledgeDisabled(),
                a.getIsBuiltin(),
                a.getToolKnowledge(),
                a.getToolBuiltin(),
                a.getToolSkill(),
                a.getToolArtifact(),
                a.getToolMcp(),
                a.getToolBrowser(),
                a.getToolWebsearch(),
                a.getToolHttp(),
                a.getToolWorkflow(),
                a.getMemoryMode(),
                a.getGoalEnabled(),
                a.getToolApprovalMode(),
                a.getPermissionPreset(),
                a.getToolDeny(),
                a.getMaxToolSteps(),
                a.getSkills(),
                a.getMcps(),
                a.getBuiltinTools(),
                a.getHttpTools(),
                a.getWorkflowTools(),
                a.getCallbackUrl(),
                a.isCallbackSecretSet(),
                a.getIsSubagent(),
                a.getSubAgentIds(),
                a.getIsDefault(),
                a.getDisabled(),
                a.getCreatedBy(),
                a.getManageable(),
                a.getPublished(),
                a.getQueryParams(),
                a.getCreateTime(),
                a.getUpdateTime());
    }
}
