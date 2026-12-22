package com.wenqu.ai.vo.agent;

import java.time.LocalDateTime;
import com.wenqu.ai.model.Agent;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 智能体视图（列表 / 详情 / 创建 / 编辑 / 回滚返回共用）。
 * <p>字段与 {@link Agent} 对外序列化保持一致：{@code callbackSecret} 密文按实体约定不外泄
 * （实体 getter 带 {@code @JsonIgnore}），这里只保留 {@code callbackSecretSet} 徽标位。
 */
@Schema(description = "智能体视图（列表 / 详情 / 创建 / 编辑 / 回滚返回共用）")
public record AgentVo(
        @Schema(description = "智能体 ID")
        String id,
        @Schema(description = "智能体名称")
        String name,
        @Schema(description = "图标：wenqu=问渠品牌标 / emoji / 空=默认图标")
        String icon,
        @Schema(description = "描述")
        String description,
        @Schema(description = "系统提示词（空=使用内置默认提示词）")
        String systemPrompt,
        @Schema(description = "库内再细选的文档 ID（逗号分隔；空=不细选）")
        String knowledgeScope,
        @Schema(description = "关联知识库 ID（逗号分隔；空=使用默认知识库）")
        String knowledgeBaseIds,
        @Schema(description = "检索标签收窄（逗号分隔；空=不按标签过滤）")
        String knowledgeTags,
        @Schema(description = "文档级检索条件 JSON（fileTypes/updatedWithinDays；空=不限）")
        String knowledgeFilter,
        @Schema(description = "不使用知识库：1=纯角色智能体（跳过检索链路） 0/NULL=使用")
        Integer knowledgeDisabled,
        @Schema(description = "是否内置「问渠」：1=是（每租户唯一，仅管理员可配） 0=普通")
        Integer isBuiltin,
        @Schema(description = "知识库检索工具：1=强制开 0=强制关 null=继承全局")
        Integer toolKnowledge,
        @Schema(description = "内置工具：1=强制开 0=强制关 null=继承全局")
        Integer toolBuiltin,
        @Schema(description = "技能工具：1=强制开 0=强制关 null=继承全局")
        Integer toolSkill,
        @Schema(description = "产物交付工具：1=强制开 0=强制关 null=继承全局")
        Integer toolArtifact,
        @Schema(description = "MCP 工具：1=强制开 0=强制关 null=继承全局")
        Integer toolMcp,
        @Schema(description = "浏览器操作工具：1=强制开 0=强制关 null=继承平台开关")
        Integer toolBrowser,
        @Schema(description = "联网搜索工具：1=强制开 0=强制关 null=继承全局")
        Integer toolWebsearch,
        @Schema(description = "HTTP 工具集：1=强制开 0=强制关 null=继承全局")
        Integer toolHttp,
        @Schema(description = "工作流工具：1=强制开 0=强制关 null=继承全局")
        Integer toolWorkflow,
        @Schema(description = "记忆域：NULL/0=跟随全局 1=专属 2=叠加")
        Integer memoryMode,
        @Schema(description = "目标模式开关：1=开 0=关 NULL=开")
        Integer goalEnabled,
        @Schema(description = "有副作用工具审批：auto=自动 ask=逐项确认 off=禁用这两类；NULL=跟随权限档位建议")
        String toolApprovalMode,
        @Schema(description = "权限档位：research/standard/autonomous；NULL=跟随平台默认档")
        String permissionPreset,
        @Schema(description = "工具黑名单（逗号分隔的工具名；空=不禁用）")
        String toolDeny,
        @Schema(description = "单轮工具调用步数上限（NULL=跟随平台默认 0=不限制）")
        Integer maxToolSteps,
        @Schema(description = "技能范围（NULL=跟随全局 空串=不用 逗号串=只用这些）")
        String skills,
        @Schema(description = "MCP Server 范围（NULL=跟随全局 空串=一个都不连 逗号串=只连这些）")
        String mcps,
        @Schema(description = "内置工具范围（NULL=跟随全局 空串=不用 逗号串=只用这些）")
        String builtinTools,
        @Schema(description = "HTTP 工具集配置 JSON（凭据为 JWE 密文）")
        String httpTools,
        @Schema(description = "挂载为对话工具的已发布工作流 ID（JSON 数组）")
        String workflowTools,
        @Schema(description = "轮终回调地址（空=不回调）")
        String callbackUrl,
        @Schema(description = "是否已配置回调签名密钥（密钥本体不外泄）")
        boolean callbackSecretSet,
        @Schema(description = "是否子智能体：0=主智能体（可对话页选用） 1=子智能体（仅可被委派）")
        Integer isSubagent,
        @Schema(description = "主智能体可委派的子智能体 ID（逗号分隔；空=不派遣任何助手）")
        String subAgentIds,
        @Schema(description = "是否默认智能体：1=是 0=否")
        Integer isDefault,
        @Schema(description = "是否停用：1=停用 0/NULL=启用")
        Integer disabled,
        @Schema(description = "创建人 uid")
        String createdBy,
        @Schema(description = "当前请求者是否可管理：1=是 0=否（仅前端收起入口用，真正判权在写路径）")
        Integer manageable,
        @Schema(description = "公开发布状态：1=发布中 0=未发布/已停用")
        Integer published,
        @Schema(description = "本智能体的检索开关覆盖 JSON（如 rerank.enabled=false）；空=跟随")
        String queryParams,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "更新时间")
        LocalDateTime updateTime) {

    /** 从实体映射为响应视图。 */
    public static AgentVo from(Agent a) {
        if (a == null){ return null; }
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
