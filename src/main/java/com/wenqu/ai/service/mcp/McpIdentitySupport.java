package com.wenqu.ai.service.mcp;

import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.model.User;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.agent.AgentAvailableVo;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;

/**
 * 平台级 MCP 入口的身份装载与可见范围（从 {@link McpServerService} 抽出）。
 */
final class McpIdentitySupport {

    private McpIdentitySupport() {
    }

    /**
     * 以 Key 所属用户的身份执行：装载 RequestUser（检索可见性、智能体可读性都读它）
     * 并在结束时清理——MCP 请求跑在池化线程上，不清会污染下一次请求。
     */
    static McpSchema.CallToolResult withIdentity(McpServerService service, ApiKey key,
                                                 Supplier<McpSchema.CallToolResult> body) {
        if (key == null || key.getCreatedBy() == null || key.getCreatedBy().isBlank()) {
            return McpRequestSupport.toolError("凭据缺失或 Key 无归属用户");
        }
        User u = service.userMapper().selectById(key.getCreatedBy());
        if (u == null){ return McpRequestSupport.toolError("Key 所属用户不存在"); }
        RequestUser.set(u.getUid(), u.getDepartmentId(), service.userRoleService().rolesOf(u.getUid()));
        try {
            return body.get();
        } finally {
            RequestUser.clear();
        }
    }

    /** 当前身份可见的知识库 id（与知识库页列表同口径） */
    static Set<String> visibleKbIds(McpServerService service) {
        ResourceVisibilityService.Principal p = new ResourceVisibilityService.Principal(
                RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
        Set<String> ids = new HashSet<>();
        for (KnowledgeBase kb : service.knowledgeBaseService().list()) {
            if (service.visibility().canReadBuiltinKb(p, kb.getBuiltin(), kb.getCreatedBy())) {
                ids.add(kb.getId());
            }
        }
        return ids;
    }

    /** 当前身份可用的智能体 id（与对话页下拉同口径，子智能体不在其中） */
    static Set<String> visibleAgentIds(McpServerService service) {
        Set<String> ids = new HashSet<>();
        for (AgentAvailableVo a : service.agentService().available()) {
            if (a.id() != null){ ids.add(a.id()); }
        }
        return ids;
    }
}
