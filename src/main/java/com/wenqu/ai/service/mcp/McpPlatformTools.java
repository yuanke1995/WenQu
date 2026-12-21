package com.wenqu.ai.service.mcp;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.model.AgentShare;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.agent.AgentAvailableVo;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;

/**
 * 平台级 MCP 入口的固定工具集（从 {@link McpServerService} 抽出）。
 * <p>名字固定 ⇒ 权限在 handler 内按身份裁决，不靠工具名区分人。
 */
final class McpPlatformTools {

    private McpPlatformTools() {
    }

    /** 平台级固定工具集（名字固定 ⇒ 权限在 handler 内按身份裁决，不靠工具名区分人） */
    static McpStatelessServerFeatures.SyncToolSpecification[] platformTools(McpServerService service) {
        return new McpStatelessServerFeatures.SyncToolSpecification[]{
                new McpStatelessServerFeatures.SyncToolSpecification(
                        tool("wenqu_search_knowledge", "检索知识库",
                                "在调用者可见的知识库中检索与关键词相关的片段（含章节路径、标题、正文）。"
                                        + "kbId 留空 = 检索全部可见库；结果已按相关度门槛过滤，未命中会明确说明。",
                                props("query", "string", "检索关键词或短语，越精准越好（可含功能名/字段名/操作对象）",
                                        "topK", "integer", "返回条数 1~5，默认 5",
                                        "kbId", "string", "可选：限定在某个知识库内检索（用 wenqu_list_knowledge_bases 取 id）"),
                                List.of("query")),
                        (ctx, call) -> searchKnowledge(service, ctx, call)),
                new McpStatelessServerFeatures.SyncToolSpecification(
                        tool("wenqu_ask", "向智能体提问",
                                "跑一次完整问答（检索 + 模型作答），拿到完整回答文本。"
                                        + "agentId 留空 = 按调用者的默认配置问答；传入则按该智能体的提示词、模型与知识库范围作答。"
                                        + "需要多轮上下文时把上一次返回的 sessionId 传回来。",
                                props("question", "string", "提问内容",
                                        "agentId", "string", "可选：指定智能体（用 wenqu_list_agents 取 id）",
                                        "sessionId", "string", "可选：上一次调用返回的会话 ID，传入可续接上下文"),
                                List.of("question")),
                        (ctx, call) -> McpPlatformAsk.askPlatform(service, ctx, call)),
                new McpStatelessServerFeatures.SyncToolSpecification(
                        tool("wenqu_list_knowledge_bases", "列出可见知识库",
                                "返回调用者可见的知识库 id 与名称（检索时可指定 kbId 限定范围）。",
                                Map.of(), List.of()),
                        (ctx, call) -> listKnowledgeBases(service, ctx)),
                new McpStatelessServerFeatures.SyncToolSpecification(
                        tool("wenqu_list_agents", "列出可用智能体",
                                "返回调用者可使用的智能体 id、名称与描述（wenqu_ask 的 agentId 从这里取）。",
                                Map.of(), List.of()),
                        (ctx, call) -> listAgents(service, ctx))
        };
    }

    private static McpSchema.CallToolResult searchKnowledge(McpServerService service, McpTransportContext ctx,
                                                            McpSchema.CallToolRequest call) {
        ApiKey key = McpRequestSupport.apiKeyOf(ctx);
        return McpAuditSupport.audit(service, new McpAuditSupport.AuditEntry(
                "platform", "wenqu_search_knowledge",
                McpRequestSupport.keyOwner(key), McpRequestSupport.keyRef(key),
                key == null ? null : key.getId(), null, McpRequestSupport.ipOf(ctx),
                () -> searchKnowledgeBody(service, key, call)));
    }

    private static McpSchema.CallToolResult searchKnowledgeBody(McpServerService service, ApiKey key,
                                                                McpSchema.CallToolRequest call) {
        Map<String, Object> args = McpRequestSupport.argsOf(call);
        String query = McpRequestSupport.text(args.get("query"));
        if (query.isEmpty()){ return McpRequestSupport.toolError("参数 query 不能为空"); }
        Integer topK = args.get("topK") == null ? null : McpRequestSupport.toInt(args.get("topK"));
        String kbId = McpRequestSupport.text(args.get("kbId"));
        return McpIdentitySupport.withIdentity(service, key, () -> {
            if (!kbId.isEmpty() && !McpIdentitySupport.visibleKbIds(service).contains(kbId)) {
                return McpRequestSupport.toolError(
                        "kbId 不存在或不在可见范围内（用 wenqu_list_knowledge_bases 查看）");
            }
            // 检索范围显式传参：免登录对外端点跑在池化线程上，用 ThreadLocal 传库界一旦漏清，
            // 就会把上一个人的库界留给下一个人（越权读库）。工具不持有跨调用的可变状态。
            KnowledgeRetrievalTool.KbScope scope = new KnowledgeRetrievalTool.KbScope(
                    kbId.isEmpty() ? null : List.of(kbId), null);
            // 注册器传 null：对外调用没有「本轮回答」可注册引用，结果保持【片段N】格式
            return McpRequestSupport.ok(
                    service.knowledgeRetrievalTool().searchKnowledge(query, topK, scope, null));
        });
    }

    private static McpSchema.CallToolResult listKnowledgeBases(McpServerService service, McpTransportContext ctx) {
        ApiKey key = McpRequestSupport.apiKeyOf(ctx);
        return McpAuditSupport.audit(service, new McpAuditSupport.AuditEntry(
                "platform", "wenqu_list_knowledge_bases",
                McpRequestSupport.keyOwner(key), McpRequestSupport.keyRef(key),
                key == null ? null : key.getId(), null, McpRequestSupport.ipOf(ctx),
                () -> McpIdentitySupport.withIdentity(service, key, () -> {
                    ResourceVisibilityService.Principal p = new ResourceVisibilityService.Principal(
                            RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (KnowledgeBase kb : service.knowledgeBaseService().list()) {
                        // 消费侧库门：官方内置库（手册）登录即可读；其余谁建归谁
                        if (!service.visibility().canReadBuiltinKb(p, kb.getBuiltin(), kb.getCreatedBy())) {
                            continue;
                        }
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", kb.getId());
                        m.put("name", kb.getName() == null ? "" : kb.getName());
                        m.put("isDefault", kb.getIsDefault() != null && kb.getIsDefault() == 1);
                        out.add(m);
                    }
                    return McpRequestSupport.ok(JSON.toJSONString(out));
                })));
    }

    /**
     * 列出可用智能体，并标出**哪些已经开放了独立的 MCP 端点**。
     *
     * <p>平台级入口能问任何智能体（{@code wenqu_ask} + agentId），但想让某个智能体**单独**接进
     * Claude / Cursor（工具名、提示词、权限都是那一个），得去它的「公开发布 → MCP 端点」拿地址。
     * 外部调用方在 MCP 里也能看到已开放的端点——这里把它们直接标出来。
     *
     * <p>只标出 {@code mcpEnabled=1 且未停用} 的：停用的分享会让端点立即失效，标出来等于给个死链。
     */
    private static McpSchema.CallToolResult listAgents(McpServerService service, McpTransportContext ctx) {
        ApiKey key = McpRequestSupport.apiKeyOf(ctx);
        return McpAuditSupport.audit(service, new McpAuditSupport.AuditEntry(
                "platform", "wenqu_list_agents",
                McpRequestSupport.keyOwner(key), McpRequestSupport.keyRef(key),
                key == null ? null : key.getId(), null, McpRequestSupport.ipOf(ctx),
                () -> McpIdentitySupport.withIdentity(service, key,
                        () -> McpRequestSupport.ok(JSON.toJSONString(agentsWithEndpoints(service))))));
    }

    /** agentService.available() 的可读清单 + 已开放的 MCP 端点（没有端点就不加这个字段） */
    private static List<Map<String, Object>> agentsWithEndpoints(McpServerService service) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (AgentAvailableVo a : service.agentService().available()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.id());
            m.put("name", a.name());
            m.put("description", a.description());
            m.put("isDefault", a.isDefault());
            m.put("icon", a.icon());
            m.put("isBuiltin", a.isBuiltin());
            m.put("goalEnabled", a.goalEnabled());
            m.put("permissionPreset", a.permissionPreset());
            AgentShare share = service.agentShareService().getByAgent(a.id());
            boolean live = share != null
                    && Integer.valueOf(1).equals(share.getEnabled())
                    && Integer.valueOf(1).equals(share.getMcpEnabled());
            if (live) {
                m.put("mcpEndpoint", McpServerService.ENDPOINT_PREFIX + share.getToken());
            }
            out.add(m);
        }
        return out;
    }

    private static McpSchema.Tool tool(String name, String title, String description,
                                       Map<String, Object> props, List<String> required) {
        return McpSchema.Tool.builder()
                .name(name).title(title).description(description)
                .inputSchema(new McpSchema.JsonSchema("object", props, required, false, null, null))
                .build();
    }

    /** 按三元组（name, type, description）拼 JsonSchema 的 properties */
    private static Map<String, Object> props(String... triples) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 2 < triples.length; i += 3) {
            m.put(triples[i], Map.of("type", triples[i + 1], "description", triples[i + 2]));
        }
        return m;
    }
}
