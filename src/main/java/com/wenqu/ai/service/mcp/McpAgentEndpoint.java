package com.wenqu.ai.service.mcp;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentShare;
import com.wenqu.ai.model.User;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * per-agent MCP 端点的解析与工具定义（从 {@link McpServerService} 抽出）。
 */
final class McpAgentEndpoint {

    /** 解析结果：分享配置 + 智能体 + 发布者（身份来源）+ 游客模型引用 */
    record Resolved(AgentShare share, Agent agent, User owner, String modelRef) {
    }

    /**
     * token → 可用的 MCP 端点上下文。逐项 fail-loud（与游客分享同口径）：
     * 分享不存在/已停用 → 404；未开启 MCP → 404；智能体或发布者缺失 → 404；模型不可用 → 404。
     */
    static Resolved resolve(McpServerService service, String token) {
        var guest = service.agentShareService().resolveGuest(token);
        if (guest.share().getMcpEnabled() == null || guest.share().getMcpEnabled() != 1) {
            throw new BizException("该智能体未开启 MCP 端点");
        }
        User owner = guest.owner();
        if (owner.getStatus() != null && owner.getStatus() == 0) {
            throw new BizException("分享不存在或已停止访问");
        }
        String modelRef = guest.share().getModelRef() == null ? "" : guest.share().getModelRef();
        // 发布后模型可能被停用/删除：每次调用都复核（fail-loud，而不是拿到空模型静默报错）
        if (!modelRef.isBlank()) {
            service.modelRegistryService().assertUsable(modelRef, owner.getUid(),
                    service.userRoleService().primaryRole(owner.getUid()));
        }
        return new Resolved(guest.share(), guest.agent(), owner, modelRef);
    }

    /**
     * 该智能体对应的工具：名字取自智能体名（ASCII 化），中文名退化成 agentId 前 8 位——
     * MCP 工具名要求可预测的 ASCII 标识，中文名直接用作 name 会被严格校验拒绝。
     */
    static McpSchema.Tool buildTool(Agent agent) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("question", Map.of("type", "string",
                "description", "提问内容（会检索该智能体的知识库并按其提示词作答）"));
        props.put("sessionId", Map.of("type", "string",
                "description", "可选：上一次调用返回的会话 ID，传入可续接上下文；不传则开启新会话"));
        McpSchema.JsonSchema schema = new McpSchema.JsonSchema(
                "object", props, List.of("question"), false, null, null);
        return McpSchema.Tool.builder()
                .name(toolName(agent))
                .title(agentName(agent))
                .description("向问渠智能体「" + agentName(agent) + "」提问并获取完整回答"
                        + "（自动检索其知识库、按该智能体的提示词与工具配置作答）。"
                        + "适合需要该智能体专业知识的问答；不需要上下文时每次调用都是独立的一轮。")
                .inputSchema(schema)
                .build();
    }

    /** 工具名：ask-{智能体名 ASCII 化}，中文名退化成 ask-agent-{id 前 8 位} */
    static String toolName(Agent agent) {
        String slug = agent.getName() == null ? "" : agent.getName()
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        if (slug.isBlank()) {
            String id = agent.getId() == null ? "" : agent.getId();
            slug = "agent-" + id.substring(0, Math.min(8, id.length()));
        }
        return ("ask-" + slug).substring(0, Math.min(64, ("ask-" + slug).length()));
    }

    static String agentName(Agent agent) {
        return agent.getName() == null || agent.getName().isBlank() ? "未命名智能体" : agent.getName();
    }
}
