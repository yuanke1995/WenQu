package com.wenqu.ai.service.mcp;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.McpCallLogMapper;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.model.AgentShare;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.model.McpCallLog;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.util.Hashes;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.agent.AgentAvailableVo;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.server.transport.ServerTransportSecurityException;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;

/**
 * MCP（Model Context Protocol）服务端：把「已发布的智能体」对外暴露成 MCP Server，
 * 供 Claude Desktop / Cursor / 其他 Agent 以标准协议调用（双向 MCP 的 Server 一半）。
 * <p>
 * <b>形态（对标 Dify「把应用发布为 MCP Server」）</b>：一个智能体一个端点 {@code /ai/mcp/{token}}，
 * token 即凭据（与网页分享 {@code /s/{token}} 同源、同一条 {@code c_ai_agent_share} 记录），
 * 开启/停用/撤销与分享共用一套操作；端点暴露 <b>一个</b> 以该智能体命名的提问工具。
 * <p>
 * <b>安全模型（复用游客分享的既有结论，不另起一套）</b>：
 * <ul>
 *   <li>身份：检索可见性与默认模型按<b>发布者</b>执行（{@code created_by}）——发布即授权；</li>
 *   <li>能力：走 {@code ChatService.chat} 的 guestMode，工具白名单收窄到知识检索与内置项，
 *       沙盒/产物/个人技能/个人 MCP 等身份敏感能力一律不暴露；</li>
 *   <li>凭据：URL 路径里的 token，停用（enabled=0）或未开启 MCP（mcp_enabled=0）或撤销（删行）立即失效；</li>
 *   <li>限频：优先按客户端 IP（取不到时按 token）走 chat 桶，防止单个端点被打爆；</li>
 *   <li>DNS rebinding：按 MCP 规范校验 Origin（浏览器型客户端），非浏览器客户端无 Origin 不受影响。</li>
 * </ul>
 * <p>
 * <b>实现要点</b>：传输用 {@link WebMvcStatelessServerTransport}（无状态 Streamable HTTP）——
 * 每次请求都是完整的一次性对话，无需在服务端保存 MCP 会话；也正因为无状态，
 * 这里可以<b>按请求</b>构建 transport 与 server，工具名能跟随智能体当前的名称，
 * 且不需要维护"配置变更后重建实例"的缓存一致性（改了配置下一次请求就生效）。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class McpServerService {

    /** 端点路径前缀（context-path /ai 之外）：完整对外地址为 {origin}/ai/mcp/{token} */
    public static final String ENDPOINT_PREFIX = "/mcp/";
    /** 路由 pattern（转发层用它接住所有 token 的请求） */
    public static final String ENDPOINT_PATTERN = "/mcp/{token}";
    /** 平台级入口路径（不带 token）：完整对外地址为 {origin}/ai/mcp */
    public static final String PLATFORM_ENDPOINT = "/mcp";

    /**
     * MCP 访客会话 uid 前缀（非真实用户；SessionService 按 owner 精确匹配天然隔离）。
     * public 是为了让 {@code SessionService} 的闲置回收能按同一前缀圈定这批会话——
     * 它们没有主人可删（外部客户端只持 token），不回收就只增不减。
     */
    public static final String MCP_VISITOR_UID_PREFIX = "mcp-visitor:";
    /** 传输上下文 key：分享 token */
    private static final String CTX_TOKEN = "wenqu.mcp.token";
    /** 传输上下文 key：客户端 IP（限频用） */
    private static final String CTX_IP = "wenqu.mcp.ip";
    /** 单条提问长度上限（与游客对话同口径） */
    private static final int MAX_QUESTION_CHARS = 8000;
    /**
     * 单次回答随附的来源条数上限。
     *
     * <p>来源清单是给外部客户端「核答案」用的，不是把检索结果整包倒出去——超出的条数在外发文本里
     * 以「另有 N 条未列出」交代，不静默截断（截断而不说，客户端会以为引用只有这些）。
     */
    private static final int MAX_SOURCES_OUT = 20;
    /** Origin 未配置允许列表时放行的回环主机（本地自部署/本机客户端） */
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    /** 平台级入口的访客会话 uid 前缀（会话不进任何人的会话列表，但归属可追溯） */
    private static final String MCP_CLIENT_UID_PREFIX = "mcp-client:";
    /** 传输上下文 key：平台级入口解析出的 API Key 记录 */
    private static final String CTX_API_KEY = "wenqu.mcp.apiKey";

    private final AgentShareService agentShareService;
    private final SessionService sessionService;
    private final ChatService chatService;
    /** 超时要把那一轮真的叫停（见 {@link #askPlatformBody} 与 {@link #ask} 的超时分支） */
    private final ChatRunRuntime runRuntime;
    private final RateLimitService rateLimitService;
    private final ModelRegistryService modelRegistryService;
    private final ConfigService configService;
    private final ApiKeyService apiKeyService;
    private final UserMapper userMapper;
    private final KnowledgeRetrievalTool knowledgeRetrievalTool;
    private final KnowledgeBaseService knowledgeBaseService;
    private final AgentService agentService;
    private final ResourceVisibilityService visibility;
    private final McpCallLogMapper mcpCallLogMapper;
    private final MessageMapper messageMapper;
    private final UserRoleService userRoleService;

    public McpServerService(AgentShareService agentShareService, SessionService sessionService,
                            ChatService chatService, ChatRunRuntime runRuntime,
                            RateLimitService rateLimitService,
                            ModelRegistryService modelRegistryService, ConfigService configService,
                            ApiKeyService apiKeyService, UserMapper userMapper,
                            KnowledgeRetrievalTool knowledgeRetrievalTool,
                            KnowledgeBaseService knowledgeBaseService, AgentService agentService,
                            ResourceVisibilityService visibility, McpCallLogMapper mcpCallLogMapper,
                            MessageMapper messageMapper, UserRoleService userRoleService) {
        this.agentShareService = agentShareService;
        this.sessionService = sessionService;
        this.chatService = chatService;
        this.runRuntime = runRuntime;
        this.rateLimitService = rateLimitService;
        this.modelRegistryService = modelRegistryService;
        this.configService = configService;
        this.apiKeyService = apiKeyService;
        this.userMapper = userMapper;
        this.knowledgeRetrievalTool = knowledgeRetrievalTool;
        this.knowledgeBaseService = knowledgeBaseService;
        this.agentService = agentService;
        this.visibility = visibility;
        this.mcpCallLogMapper = mcpCallLogMapper;
        this.messageMapper = messageMapper;
        this.userRoleService = userRoleService;
    }

    /** MCP 端点总开关（mcp.server.enabled，默认关：不主动对外暴露能力） */
    public boolean enabled() {
        return configService.getBoolean("mcp.server.enabled");
    }

    /**
     * 处理一次 Streamable HTTP 请求：解析 token → 构建该智能体的无状态 MCP Server → 交给传输层处理。
     * <p>
     * token 无效/未开启/已停用一律 404（不泄露存在性，与游客分享同口径）。
     */
    public ServerResponse handle(ServerRequest request) throws Exception {
        String token = request.pathVariable("token");
        if (!enabled()) {
            return jsonError(HttpStatus.NOT_FOUND, "MCP 端点未启用（可在系统设置开启）");
        }
        Resolved resolved;
        try {
            resolved = resolve(token);
        } catch (BizException e) {
            log.warn("[MCP-SERVER] 端点解析失败 token={}***: {}", tokenPrefix(token), e.getMessage());
            return jsonError(HttpStatus.NOT_FOUND, e.getMessage());
        }
        WebMvcStatelessServerTransport transport = WebMvcStatelessServerTransport.builder()
                .messageEndpoint(ENDPOINT_PREFIX + token)
                .contextExtractor(req -> McpTransportContext.create(Map.of(
                        CTX_TOKEN, token, CTX_IP, clientIp(req))))
                // MCP 规范要求 HTTP 传输校验 Origin（防 DNS rebinding 攻击）
                .securityValidator(this::validateHeaders)
                .build();
        McpServer.sync(transport)
                .serverInfo(new McpSchema.Implementation("wenqu", "1.0.0"))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .instructions("问渠智能体「" + agentName(resolved.agent()) + "」的 MCP 端点。"
                        + "调用唯一工具即可向该智能体提问，它会检索自己的知识库并给出完整回答。")
                .tools(new McpStatelessServerFeatures.SyncToolSpecification(
                        buildTool(resolved.agent()), (ctx, call) -> ask(resolved, ctx, call)))
                .build();
        // 传输层自己的 RouterFunction 绑定的是本 token 的具体路径，这里把请求交给它处理
        return transport.getRouterFunction().route(request)
                .orElseThrow(() -> new IllegalStateException("MCP 传输层路由未命中: " + tokenPrefix(token)))
                .handle(request);
    }

    // ==================== 平台级入口 /ai/mcp（API Key 凭据 + 固定元工具集） ====================

    /**
     * 平台级入口：一个地址暴露整套能力，凭据是请求头里的 API Key，身份 = Key 的创建者。
     * <p>
     * 与 per-agent 端点的分工：端点不属于某个智能体，工具集固定（无状态传输下 tools 在注册时就固定，
     * 不能按凭据动态变化），因此<b>权限在每个 handler 内按身份裁决</b>——可见的知识库、可用的智能体
     * 与这个人在网页上看到的完全一致（复用 ResourceVisibilityService 与 AgentService 的既有口径）。
     */
    public ServerResponse handlePlatform(ServerRequest request) throws Exception {
        if (!enabled()) {
            return jsonError(HttpStatus.NOT_FOUND, "MCP 端点未启用（可在系统设置开启）");
        }
        String plainKey = credential(request);
        ApiKey key = plainKey.isEmpty() ? null : apiKeyService.verify(plainKey);
        if (key == null || key.getMcpEnabled() == null || key.getMcpEnabled() != 1) {
            log.warn("[MCP-SERVER] 平台级入口凭据无效或未授权 ip={}", clientIp(request));
            return jsonError(HttpStatus.UNAUTHORIZED, "API Key 无效，或未授权访问 MCP 入口（需在「API 密钥」中开启）");
        }
        WebMvcStatelessServerTransport transport = WebMvcStatelessServerTransport.builder()
                .messageEndpoint(PLATFORM_ENDPOINT)
                .contextExtractor(req -> McpTransportContext.create(Map.of(
                        CTX_API_KEY, key, CTX_IP, clientIp(req))))
                .securityValidator(this::validateHeaders)
                .build();
        McpServer.sync(transport)
                .serverInfo(new McpSchema.Implementation("wenqu", "1.0.0"))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .instructions("问渠（WenQu）知识中枢：可检索调用者可见的知识库、向智能体提问、"
                        + "列出可见的知识库与可用智能体。所有能力都按调用者自身的可见范围执行。")
                .tools(platformTools())
                .build();
        apiKeyService.touchLastUsed(key.getId());
        return transport.getRouterFunction().route(request)
                .orElseThrow(() -> new IllegalStateException("MCP 传输层路由未命中（平台级入口）"))
                .handle(request);
    }

    /** 平台级固定工具集（名字固定 ⇒ 权限在 handler 内按身份裁决，不靠工具名区分人） */
    private McpStatelessServerFeatures.SyncToolSpecification[] platformTools() {
        return new McpStatelessServerFeatures.SyncToolSpecification[]{
                new McpStatelessServerFeatures.SyncToolSpecification(
                        tool("wenqu_search_knowledge", "检索知识库",
                                "在调用者可见的知识库中检索与关键词相关的片段（含章节路径、标题、正文）。"
                                        + "kbId 留空 = 检索全部可见库；结果已按相关度门槛过滤，未命中会明确说明。",
                                props("query", "string", "检索关键词或短语，越精准越好（可含功能名/字段名/操作对象）",
                                        "topK", "integer", "返回条数 1~5，默认 5",
                                        "kbId", "string", "可选：限定在某个知识库内检索（用 wenqu_list_knowledge_bases 取 id）"),
                                List.of("query")),
                        this::searchKnowledge),
                new McpStatelessServerFeatures.SyncToolSpecification(
                        tool("wenqu_ask", "向智能体提问",
                                "跑一次完整问答（检索 + 模型作答），拿到完整回答文本。"
                                        + "agentId 留空 = 按调用者的默认配置问答；传入则按该智能体的提示词、模型与知识库范围作答。"
                                        + "需要多轮上下文时把上一次返回的 sessionId 传回来。",
                                props("question", "string", "提问内容",
                                        "agentId", "string", "可选：指定智能体（用 wenqu_list_agents 取 id）",
                                        "sessionId", "string", "可选：上一次调用返回的会话 ID，传入可续接上下文"),
                                List.of("question")),
                        this::askPlatform),
                new McpStatelessServerFeatures.SyncToolSpecification(
                        tool("wenqu_list_knowledge_bases", "列出可见知识库",
                                "返回调用者可见的知识库 id 与名称（检索时可指定 kbId 限定范围）。",
                                Map.of(), List.of()),
                        (ctx, call) -> listKnowledgeBases(ctx)),
                new McpStatelessServerFeatures.SyncToolSpecification(
                        tool("wenqu_list_agents", "列出可用智能体",
                                "返回调用者可使用的智能体 id、名称与描述（wenqu_ask 的 agentId 从这里取）。",
                                Map.of(), List.of()),
                        (ctx, call) -> listAgents(ctx))
        };
    }

    private McpSchema.CallToolResult searchKnowledge(McpTransportContext ctx, McpSchema.CallToolRequest call) {
        ApiKey key = apiKeyOf(ctx);
        return audit("platform", "wenqu_search_knowledge", keyOwner(key), keyRef(key),
                key == null ? null : key.getId(), null, ipOf(ctx), () -> searchKnowledgeBody(key, call));
    }

    private McpSchema.CallToolResult searchKnowledgeBody(ApiKey key, McpSchema.CallToolRequest call) {
        Map<String, Object> args = argsOf(call);
        String query = text(args.get("query"));
        if (query.isEmpty()){ return toolError("参数 query 不能为空"); }
        Integer topK = args.get("topK") == null ? null : toInt(args.get("topK"));
        String kbId = text(args.get("kbId"));
        return withIdentity(key, () -> {
            if (!kbId.isEmpty() && !visibleKbIds().contains(kbId)) {
                return toolError("kbId 不存在或不在可见范围内（用 wenqu_list_knowledge_bases 查看）");
            }
            // 检索范围显式传参：免登录对外端点跑在池化线程上，用 ThreadLocal 传库界一旦漏清，
            // 就会把上一个人的库界留给下一个人（越权读库）。工具不持有跨调用的可变状态。
            KnowledgeRetrievalTool.KbScope scope = new KnowledgeRetrievalTool.KbScope(
                    kbId.isEmpty() ? null : List.of(kbId), null);
            // 注册器传 null：对外调用没有「本轮回答」可注册引用，结果保持【片段N】格式
            return ok(knowledgeRetrievalTool.searchKnowledge(query, topK, scope, null));
        });
    }

    private McpSchema.CallToolResult askPlatform(McpTransportContext ctx, McpSchema.CallToolRequest call) {
        ApiKey key = apiKeyOf(ctx);
        String agentId = text(argsOf(call).get("agentId"));
        return audit("platform", "wenqu_ask", keyOwner(key), keyRef(key),
                key == null ? null : key.getId(), agentId.isEmpty() ? null : agentId, ipOf(ctx),
                () -> askPlatformBody(key, ctx, call));
    }

    private McpSchema.CallToolResult askPlatformBody(ApiKey key, McpTransportContext ctx,
        McpSchema.CallToolRequest call) {
        Map<String, Object> args = argsOf(call);
        String question = text(args.get("question"));
        if (question.isEmpty()){ return toolError("参数 question 不能为空"); }
        if (question.length() > MAX_QUESTION_CHARS) {
            return toolError("单条内容过长（最多 " + MAX_QUESTION_CHARS + " 字）");
        }
        String agentId = text(args.get("agentId"));
        String sessionId = text(args.get("sessionId"));
        String ip = text(ctx.get(CTX_IP));
        try {
            rateLimitService.checkRateLimit("chat", ip.isEmpty() ? "mcp-key:" + key.getId() : "ip:" + ip);
        } catch (BizException e) {
            return toolError(e.getMessage());
        }
        return withIdentity(key, () -> {
            if (!agentId.isEmpty() && !visibleAgentIds().contains(agentId)) {
                return toolError("agentId 不存在或不可用（用 wenqu_list_agents 查看）");
            }
            // 会话挂在独立 uid 下：不污染调用者自己的会话列表，归属仍可追溯
            String owner = MCP_CLIENT_UID_PREFIX + key.getCreatedBy();
            String sid = sessionId;
            if (sid.isEmpty()) {
                sid = sessionService.createSession(owner);
            } else {
                try {
                    sessionService.assertOwned(sid, owner);
                } catch (BizException e) {
                    return toolError("sessionId 无效或不属于该 Key");
                }
            }
            long timeoutMs = Math.max(30_000, ConfigDefaults.MCP_SERVER_TIMEOUT_MS);
            CollectingSseEmitter sink = new CollectingSseEmitter();
            try {
                // 非游客模式：身份与网页问答完全一致（智能体、个人技能、个人 MCP、工具开关等按本人配置）
                chatService.chat(ChatCommand.builder()
                        .sessionId(sid).question(question).userId(key.getCreatedBy())
                        .userImages(List.of()).attachments(List.of()).skills(List.of())
                        .agentId(agentId.isEmpty() ? null : agentId).modelOverride("")
                        .build(), sink);
                if (!sink.awaitDone(timeoutMs)) {
                    // 外部客户端的耐心比这里短（MCP TypeScript 客户端默认 60s，且进度通知不延长它），
                    // 它先判死而这一轮还在流水线里跑——不叫停就是把一整轮的 token 烧在没人等的回答上。
                    runRuntime.stopTurn(sid, key.getCreatedBy());
                    return toolError("执行超时（" + timeoutMs / 1000 + " 秒），本轮已中止");
                }
                if (sink.lastError() != null && !sink.lastError().isBlank()) {
                    return toolError(sink.lastError());
                }
                String answer = sink.answer();
                if (answer.isBlank()){ return toolError("本轮未产生回答内容"); }
                // 与 per-agent 端点同一口径：文本附可读来源清单，结构化输出带 sources
                return answerWithSources(sink, sid, null);
            } finally {
                ChatRunRuntime.forgetSseChannel(sink);
            }
        });
    }

    private McpSchema.CallToolResult listKnowledgeBases(McpTransportContext ctx) {
        ApiKey key = apiKeyOf(ctx);
        return audit("platform", "wenqu_list_knowledge_bases", keyOwner(key), keyRef(key),
                key == null ? null : key.getId(), null, ipOf(ctx),
                () -> withIdentity(key, () -> {
                    ResourceVisibilityService.Principal p = new ResourceVisibilityService.Principal(
                            RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (KnowledgeBase kb : knowledgeBaseService.list()) {
                        // 消费侧库门：官方内置库（手册）登录即可读；其余谁建归谁
                        if (!visibility.canReadBuiltinKb(p, kb.getBuiltin(), kb.getCreatedBy())){ continue; }
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", kb.getId());
                        m.put("name", kb.getName() == null ? "" : kb.getName());
                        m.put("isDefault", kb.getIsDefault() != null && kb.getIsDefault() == 1);
                        out.add(m);
                    }
                    return ok(JSON.toJSONString(out));
                }));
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
    private McpSchema.CallToolResult listAgents(McpTransportContext ctx) {
        ApiKey key = apiKeyOf(ctx);
        return audit("platform", "wenqu_list_agents", keyOwner(key), keyRef(key),
                key == null ? null : key.getId(), null, ipOf(ctx),
                () -> withIdentity(key, () -> ok(JSON.toJSONString(agentsWithEndpoints()))));
    }

    /** agentService.available() 的可读清单 + 已开放的 MCP 端点（没有端点就不加这个字段） */
    private List<Map<String, Object>> agentsWithEndpoints() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (AgentAvailableVo a : agentService.available()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.id());
            m.put("name", a.name());
            m.put("description", a.description());
            m.put("isDefault", a.isDefault());
            m.put("icon", a.icon());
            m.put("isBuiltin", a.isBuiltin());
            m.put("goalEnabled", a.goalEnabled());
            m.put("permissionPreset", a.permissionPreset());
            AgentShare share = agentShareService.getByAgent(a.id());
            boolean live = share != null
                    && Integer.valueOf(1).equals(share.getEnabled())
                    && Integer.valueOf(1).equals(share.getMcpEnabled());
            if (live) {
                m.put("mcpEndpoint", ENDPOINT_PREFIX + share.getToken());
            }
            out.add(m);
        }
        return out;
    }

    // ==================== 端点解析 ====================

    /** 解析结果：分享配置 + 智能体 + 发布者（身份来源）+ 游客模型引用 */
    private record Resolved(AgentShare share, Agent agent, User owner, String modelRef) {
    }

    /**
     * token → 可用的 MCP 端点上下文。逐项 fail-loud（与游客分享同口径）：
     * 分享不存在/已停用 → 404；未开启 MCP → 404；智能体或发布者缺失 → 404；模型不可用 → 404。
     */
    private Resolved resolve(String token) {
        var guest = agentShareService.resolveGuest(token);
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
            modelRegistryService.assertUsable(modelRef, owner.getUid(), userRoleService.primaryRole(owner.getUid()));
        }
        return new Resolved(guest.share(), guest.agent(), owner, modelRef);
    }

    // ==================== 工具 ====================

    /**
     * 该智能体对应的工具：名字取自智能体名（ASCII 化），中文名退化成 agentId 前 8 位——
     * MCP 工具名要求可预测的 ASCII 标识，中文名直接用作 name 会被严格校验拒绝。
     */
    private McpSchema.Tool buildTool(Agent agent) {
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
    private String toolName(Agent agent) {
        String slug = agent.getName() == null ? "" : agent.getName()
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        if (slug.isBlank()) {
            String id = agent.getId() == null ? "" : agent.getId();
            slug = "agent-" + id.substring(0, Math.min(8, id.length()));
        }
        return ("ask-" + slug).substring(0, Math.min(64, ("ask-" + slug).length()));
    }

    /**
     * 工具执行：跑一次完整的问答流水线（复用 {@link ChatService#chat} 的游客模式），
     * 用 {@link CollectingSseEmitter} 收集完整回答后一次性返回（MCP 的 tools/call 是请求-响应语义）。
     * 外层 {@link #audit} 统一落调用审计（每次外部调用一行，可回溯）。
     */
    private McpSchema.CallToolResult ask(Resolved r, McpTransportContext ctx, McpSchema.CallToolRequest call) {
        return audit("agent", toolName(r.agent()), r.owner().getUid(),
                "token:" + tokenPrefix(r.share().getToken()), null, r.agent().getId(), ipOf(ctx),
                () -> askBody(r, ctx, call));
    }

    private McpSchema.CallToolResult askBody(Resolved r, McpTransportContext ctx, McpSchema.CallToolRequest call) {
        Map<String, Object> args = call.arguments() == null ? Map.of() : call.arguments();
        String question = text(args.get("question"));
        if (question.isEmpty()) {
            return toolError("参数 question 不能为空");
        }
        if (question.length() > MAX_QUESTION_CHARS) {
            return toolError("单条内容过长（最多 " + MAX_QUESTION_CHARS + " 字）");
        }
        // 限频：IP 优先（同一端点被多客户端共享时互不影响），取不到 IP 时退回按 token 计
        String ip = text(ctx.get(CTX_IP));
        String limitKey = ip.isEmpty() ? "mcp:" + r.share().getToken() : "ip:" + ip;
        try {
            rateLimitService.checkRateLimit("chat", limitKey);
        } catch (BizException e) {
            return toolError(e.getMessage());
        }
        // 会话归属按端点派生：持有 token 的人可以续接本端点产生的会话（与游客分享同语义）
        String visitorUid = MCP_VISITOR_UID_PREFIX + digest(r.share().getToken());
        String sessionId = text(args.get("sessionId"));
        if (sessionId.isEmpty()) {
            sessionId = sessionService.createSession(visitorUid);
        } else {
            try {
                sessionService.assertOwned(sessionId, visitorUid);
            } catch (BizException e) {
                return toolError("sessionId 无效或不属于该端点");
            }
        }
        long timeoutMs = Math.max(30_000, ConfigDefaults.MCP_SERVER_TIMEOUT_MS);
        CollectingSseEmitter sink = new CollectingSseEmitter();
        try {
            // guestMode=true：工具白名单收窄（知识检索+内置），身份按发布者装载。
            // MCP 授权名单与网页分享同一份：发布者在分享配置里勾了哪些 server，经本端点接入的
            // 外部客户端同样只在名单内获得 MCP 工具（预批语义与 ShareController 同口径）
            chatService.chat(ChatCommand.builder()
                    .sessionId(sessionId).question(question).userId(r.owner().getUid())
                    .userImages(List.of()).attachments(List.of()).skills(List.of())
                    .agentId(r.agent().getId()).modelOverride(r.modelRef()).guestMode(true)
                    .guestMcpServers(AgentShareService.guestMcpServersOf(r.share()))
                    .build(), sink);
            if (!sink.awaitDone(timeoutMs)) {
                // 同上：客户端先判死，这一轮不能留给它自己跑完烧完（口径见 askPlatformBody）
                runRuntime.stopTurn(sessionId, r.owner().getUid());
                return toolError("执行超时（" + timeoutMs / 1000 + " 秒），本轮已中止");
            }
            if (sink.lastError() != null && !sink.lastError().isBlank()) {
                return toolError(sink.lastError());
            }
            String answer = sink.answer();
            if (answer.isBlank()) {
                return toolError("本轮未产生回答内容");
            }
            // 正文里的 [N] 角标必须配上来源清单才有意义（见 sourcesOf 的说明）
            return answerWithSources(sink, sessionId, null);
        } finally {
            // 收集型通道不触发 onCompletion，必须主动清登记，否则 ChatRunRuntime 的 ACTIVE_SSE 残留
            ChatRunRuntime.forgetSseChannel(sink);
        }
    }

    // ==================== 内部 ====================

    // ==================== 调用审计（c_ai_mcp_call_log） ====================

    /**
     * 统一调用埋点：计时 → 执行 → 按 {@code isError}/异常判定结果 → 落一行调用日志。
     * 覆盖全部五个工具 handler（两类入口），是"谁在什么时候用哪个凭据调了哪个工具、
     * 成没成功、花了多久"的唯一记录点。
     * <p>
     * 日志写失败只告警不外抛：审计是旁路观察面，不能反过来打断外部客户端的正常调用；
     * 但告警必须显式出现在日志里，不允许静默吞掉。
     */
    private McpSchema.CallToolResult audit(String channel, String tool, String ownerUid, String credentialRef,
                                           String apiKeyId, String agentId, String ip,
                                           java.util.function.Supplier<McpSchema.CallToolResult> body) {
        long start = System.currentTimeMillis();
        McpSchema.CallToolResult res;
        boolean success = false;   // 兜底初始化：Error 型异常直接穿 finally 时按失败记录
        String error = null;
        try {
            res = body.get();
            success = !Boolean.TRUE.equals(res.isError());
            if (!success){ error = firstText(res); }
        } catch (RuntimeException e) {
            success = false;
            error = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage();
            res = toolError("调用处理异常: " + error);
        } finally {
            long cost = System.currentTimeMillis() - start;
            try {
                McpCallLog row = new McpCallLog();
                row.setId(UUID.randomUUID().toString());
                row.setChannel(channel);
                row.setToolName(tool);
                row.setOwnerUid(ownerUid);
                row.setCredentialRef(credentialRef);
                row.setApiKeyId(apiKeyId);
                row.setAgentId(agentId);
                row.setCallerIp(ip);
                row.setDurationMs(cost);
                row.setSuccess(success ? 1 : 0);
                row.setErrorMsg(error == null ? null : error.substring(0, Math.min(error.length(), 500)));
                row.setCreatedAt(LocalDateTime.now());
                mcpCallLogMapper.insert(row);
            } catch (Exception logEx) {
                log.warn("[MCP-AUDIT] 调用日志落库失败（不影响本次调用）: {}", logEx.getMessage());
            }
        }
        return res;
    }

    /** isError 结果里的首段文本（审计记录失败原因用） */
    private static String firstText(McpSchema.CallToolResult res) {
        try {
            if (res.content() == null || res.content().isEmpty()){ return "工具返回错误（无文本详情）"; }
            Object c = res.content().get(0);
            if (c instanceof McpSchema.TextContent tc){ return tc.text(); }
            return String.valueOf(c);
        } catch (Exception e) {
            return "工具返回错误（详情解析失败）";
        }
    }

    /** 传输上下文里的调用者 IP */
    private static String ipOf(McpTransportContext ctx) {
        return text(ctx.get(CTX_IP));
    }

    /** 平台级 Key 的归属 uid（Key 在 handlePlatform 已验真，这里防御性取值） */
    private static String keyOwner(ApiKey key) {
        return key == null || key.getCreatedBy() == null ? "" : key.getCreatedBy();
    }

    /** 平台级 Key 的审计指代：key:{id}（不落明文 Key，ID 足以与管理页对上号） */
    private static String keyRef(ApiKey key) {
        return key == null ? "" : "key:" + key.getId();
    }

    /**
     * Origin 校验（MCP 规范要求 HTTP 传输防 DNS rebinding）：
     * 无 Origin（Claude/Cursor 等本地进程客户端）直接放行；配置了允许列表则逐个比对，
     * 未配置时只允许回环地址（浏览器脚本跨域打到本机的场景仍可用）。
     */
    private void validateHeaders(Map<String, List<String>> headers) throws ServerTransportSecurityException {
        String origin = null;
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase("origin") && !e.getValue().isEmpty()) {
                origin = e.getValue().get(0);
                break;
            }
        }
        if (origin == null || origin.isBlank()){ return; }// 非浏览器客户端// 非浏览器客户端
        String raw = configService.get("mcp.server.allowedOrigins");
        if (raw != null && !raw.isBlank()) {
            for (String allowed : raw.split(",")) {
                String a = allowed.trim();
                if (!a.isEmpty() && a.equals(origin)){ return; }
            }
            throw new ServerTransportSecurityException(403, "Origin 不在允许列表内: " + origin);
        }
        String host = originHost(origin);
        if (!LOOPBACK_HOSTS.contains(host)) {
            throw new ServerTransportSecurityException(403,
                    "Origin " + origin + " 不在允许列表内（可配置 mcp.server.allowedOrigins）");
        }
    }

    /** origin（http://host:port）→ host 小写 */
    private static String originHost(String origin) {
        String s = origin.trim();
        int scheme = s.indexOf("://");
        if (scheme >= 0){ s = s.substring(scheme + 3); }
        int slash = s.indexOf('/');
        if (slash >= 0){ s = s.substring(0, slash); }
        int at = s.indexOf('@');
        if (at >= 0){ s = s.substring(at + 1); }
        int colon = s.lastIndexOf(':');
        if (colon > 0 && !s.startsWith("[")){ s = s.substring(0, colon); }
        return s.toLowerCase(Locale.ROOT);
    }

    // ==================== 平台级内部 ====================

    /** 请求头里的凭据：Authorization: Bearer &lt;key&gt; 优先，其次 X-Api-Key（与内部 API Key 口径一致） */
    private static String credential(ServerRequest req) {
        String auth = req.headers().firstHeader("Authorization");
        if (auth != null && auth.length() > 7 && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        String x = req.headers().firstHeader("X-Api-Key");
        return x == null ? "" : x.trim();
    }

    private static ApiKey apiKeyOf(McpTransportContext ctx) {
        Object v = ctx.get(CTX_API_KEY);
        return v instanceof ApiKey k ? k : null;
    }

    private static Map<String, Object> argsOf(McpSchema.CallToolRequest call) {
        return call.arguments() == null ? Map.of() : call.arguments();
    }

    private static Integer toInt(Object v) {
        try {
            return v == null ? null : Integer.valueOf(String.valueOf(v).trim());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 以 Key 所属用户的身份执行：装载 RequestUser（检索可见性、智能体可读性都读它）
     * 并在结束时清理——MCP 请求跑在池化线程上，不清会污染下一次请求。
     */
    private McpSchema.CallToolResult withIdentity(ApiKey key,
        java.util.function.Supplier<McpSchema.CallToolResult> body) {
        if (key == null || key.getCreatedBy() == null || key.getCreatedBy().isBlank()) {
            return toolError("凭据缺失或 Key 无归属用户");
        }
        User u = userMapper.selectById(key.getCreatedBy());
        if (u == null){ return toolError("Key 所属用户不存在"); }
        RequestUser.set(u.getUid(), u.getDepartmentId(), userRoleService.rolesOf(u.getUid()));
        try {
            return body.get();
        } finally {
            RequestUser.clear();
        }
    }

    /** 当前身份可见的知识库 id（与知识库页列表同口径） */
    private java.util.Set<String> visibleKbIds() {
        ResourceVisibilityService.Principal p = new ResourceVisibilityService.Principal(
                RequestUser.uid(), RequestUser.departmentId(), RequestUser.role());
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (KnowledgeBase kb : knowledgeBaseService.list()) {
            if (visibility.canReadBuiltinKb(p, kb.getBuiltin(), kb.getCreatedBy())) {
                ids.add(kb.getId());
            }
        }
        return ids;
    }

    /** 当前身份可用的智能体 id（与对话页下拉同口径，子智能体不在其中） */
    private java.util.Set<String> visibleAgentIds() {
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (AgentAvailableVo a : agentService.available()) {
            if (a.id() != null){ ids.add(a.id()); }
        }
        return ids;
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

    /**
     * 把解析失败信息变成**看得见**的描述。
     *
     * <p>为什么专门做这个：fastjson 的报错是 {@code illegal input, offset 4124, char \x1a}——
     * 那个 char 本身是个 C0 控制字符，写进日志后在终端与文本工具里**根本不显示**（表现为
     * "char " 后面什么都没有）。这里把控制字符转成可见的 {@code U+001A} 形式，
     * 下次一眼就能看出是哪个字符坏了 JSON。
     */
    private static String describeParseFailure(Exception e) {
        String msg = e.getMessage() == null ? "" : e.getMessage();
        StringBuilder out = new StringBuilder(msg.length() + 16);
        for (int i = 0; i < msg.length(); i++) {
            char c = msg.charAt(i);
            if (c < 0x20 || c == 0x7f){ out.append(String.format("U+%04X", (int) c)); }
            else { out.append(c); }
        }
        return out.toString();
    }

    /**
     * 从整包不可解析的载荷里，用括号配平单独切出 {@code sources} 数组并解析。
     *
     * <p><b>为什么需要它</b>：载荷是 {@code AgentscopeChatEngine} 手工拼接的 JSON，
     * 任何一处漏转义都会让整包非法；但 sources 那一段本身可能是良构的。正文里带着 {@code [2][3]}
     * 角标时，若整包解析失败就取不到来源清单，答案便不可溯源。
     * 本方法只做一件事：**不让一个与取来源无关的载荷缺陷，毁掉「答案可溯源」**。
     *
     * <p>切法：定位 {@code "sources":[} 之后做深度扫描，遇引号切换字符串态（认转义 \\），
     * 层次回到 0 时收尾。不猜内容、不做容错解析——切出来的片段仍要过一遍 JSON 解析，
     * 不合法就照旧返回空（宁缺勿错）。
     */
    private static JSONArray extractSourcesArray(String payload) {
        if (payload == null){ return null; }
        int at = payload.indexOf("\"sources\":");
        if (at < 0){ return null; }
        int start = payload.indexOf('[', at + "\"sources\":".length());
        if (start < 0){ return null; }
        int depth = 0;
        boolean inStr = false;
        for (int i = start; i < payload.length(); i++) {
            char c = payload.charAt(i);
            if (inStr) {
                if (c == '\\') { i++;
                continue;
                }   // 跳过被转义的字符
                if (c == '"'){ inStr = false; }
                continue;
            }
            if (c == '"') { inStr = true;
            continue;
            }
            if (c == '[' || c == '{'){ depth++; }
            else if (c == ']' || c == '}') {
                depth--;
                if (depth == 0) {
                    try {
                        JSONArray arr = JSON.parseArray(payload.substring(start, i + 1));
                        log.info("[MCP] done 载荷整体非法，但已按括号配平切出 {} 条来源", arr.size());
                        return arr;
                    } catch (Exception e) {
                        log.warn("[MCP] 切出的 sources 片段仍不可解析: {}", e.getMessage());
                        return null;
                    }
                }
            }
        }
        return null;
    }

    /**
     * 把本轮回答的来源清单从 {@code done} 事件里取出来投影成外发形状。
     *
     * <p><b>为什么必须带上</b>：回答正文里的 {@code [1][2]} 角标只有配上这份清单才有意义——
     * 「答案可溯源」是本产品对外承诺的东西，MCP 这一路也必须兑现。
     *
     * <p><b>字段白名单与不外发的边界</b>（与分享页 {@code SessionShareService.projectMessages} 同一口径）：
     * 只给文档名/章节标题/站点/相关度；<b>知识块全文（snippet）与块内图片一律不外发</b>——
     * 那是库内内容，不是协议该顺带送出去的东西。
     *
     * @param donePayload {@code done} 事件原文（可为 null，取不到就当本轮没有来源）
     * @return 投影后的来源列表（可能为空；不会返回 null）
     */
    private static List<Map<String, Object>> sourcesOf(String donePayload) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (donePayload == null || donePayload.isBlank()){ return out; }
        JSONArray arr = null;
        Exception firstError = null;
        // 三个入口依次试。为什么不是一个：fastjson2 的 parseObject 会对**完全合法**的载荷在 EOF 处
        // 抛 `illegal input`。换入口是零成本的绕行，比继续猜它的解析器行为划算。
        for (int attempt = 0; attempt < 2 && arr == null; attempt++) {
            try {
                Object parsed = attempt == 0 ? JSON.parseObject(donePayload) : JSON.parse(donePayload);
                if (parsed instanceof JSONObject o){ arr = o.getJSONArray("sources"); }
                else if (parsed instanceof java.util.Map<?, ?> m && m.get("sources") instanceof JSONArray a){ arr = a; }
            } catch (Exception ex) {
                if (firstError == null){ firstError = ex; }
            }
        }
        if (arr == null) {
            Exception e = firstError == null ? new IllegalStateException("载荷无 sources") : firstError;
            // 投影失败不该把一个已经拿到的回答变成错误：来源是附加信息，降级为「本轮无来源」。
            // 但**必须把现场记下来**：载荷本身非法时（上游手工拼 JSON 漏转义），光说"取来源失败"
            // 会让人以为投影写错了，而真正的位置在载荷构造处。只记长度与尾部——够看结构问题，
            // 又不至于把整段回答写进日志。
            log.warn("[MCP] 解析 done 载荷取来源失败，本轮按无来源外发: {}", describeParseFailure(e));
            // 只记**结尾 60 字符**：合法载荷必然以 "}" 收尾（done 载荷的尾部就是最后那几个标量字段加闭括号）。
            // 结尾停在半句上 ⇒ 载荷被截断；结尾结构完整 ⇒ 是转义问题。两者修法完全不同，
            // 这一行就是为了让下次看一眼就知道是哪一种。
            // 二级：整包解析不了 ≠ sources 取不出来。载荷是拼接出来的，某处漏转义会让整包非法，
            // 但 sources 那一段本身仍是良构 JSON 数组——用括号配平把它单独切出来。
            arr = extractSourcesArray(donePayload);
            if (arr == null){ return out; }
        }
        for (int i = 0; i < arr.size() && out.size() < MAX_SOURCES_OUT; i++) {
            JSONObject s = arr.getJSONObject(i);
            if (s == null){ continue; }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("ref", s.get("ref"));
            r.put("origin", s.get("origin"));
            r.put("sourceType", s.get("sourceType"));
            r.put("fileName", s.get("fileName"));
            r.put("siteName", s.get("siteName"));
            r.put("url", s.get("url"));
            r.put("title", s.get("title"));
            // 与分享页同一档位：有重排分用重排分，否则融合分
            Object score = s.get("rerankScore") != null ? s.get("rerankScore") : s.get("score");
            if (score != null){ r.put("score", score); }
            out.add(r);
        }
        return out;
    }

    private static String sourceTypeLabel(String type) {
        return switch (type == null ? "" : type) {
            case "official" -> "官方";
            case "external" -> "外部";
            case "upload" -> "用户上传";
            case "internal" -> "内部";
            default -> "";
        };
    }

    /**
     * 把来源清单拼成模型与人都读得懂的文本块，附在回答正文之后。
     *
     * <p>为什么要拼进正文而不只放 structuredContent：不是所有 MCP 客户端都读结构化输出，
     * 而「[1] 是哪份文档」这件事必须对最笨的客户端也成立。超出的条数如实交代，不静默截断。
     */
    private static String appendSourcesBlock(String answer, List<Map<String, Object>> sources, int total) {
        if (sources.isEmpty()){ return answer; }
        StringBuilder sb = new StringBuilder(answer);
        sb.append("\n\n---\n来源：\n");
        for (Map<String, Object> s : sources) {
            String origin = text(s.get("origin"));
            String where;
            if ("WEB".equals(origin)) {
                String site = text(s.get("siteName"));
                where = (site.isEmpty() ? "联网" : "联网 · " + site) + " " + text(s.get("url"));
            } else {
                String file = text(s.get("fileName"));
                where = file.isEmpty() ? "知识库" : "知识库 · " + file;
            }
            String title = text(s.get("title"));
            String type = sourceTypeLabel(text(s.get("sourceType")));
            if (!type.isEmpty()){ where += " · " + type; }
            String score = s.get("score") == null ? "" : " · 相关度 " + s.get("score");
            sb.append("[").append(text(s.get("ref"))).append("] ").append(where);
            if (!title.isEmpty()){ sb.append(" · ").append(title); }
            sb.append(score).append("\n");
        }
        if (total > sources.size()) {
            sb.append("（另有 ").append(total - sources.size()).append(" 条来源未列出）\n");
        }
        return sb.toString();
    }

    /**
     * 构造带来源的回答结果：文本里附可读来源清单，结构化输出里带 sources 数组。
     *
     * <p><b>两级取数</b>：先按本轮 {@code done} 载荷投影；载荷不可解析时（上游手工拼 JSON 可能漏转义），
     * 退回按会话读最近一条助手消息的 {@code sources} 列。第二级是刻意留的：
     * 「答案可溯源」是外部调用的核心价值，不该因为一个与本功能无关的载荷缺陷而整条丢掉。
     *
     * @param sink        收集型通道（已 done）
     * @param sessionId   本轮会话 id（第二级取数用）
     * @param extraFields 额外并入 structuredContent 的字段（平台级入口用，可为 null）
     */
    private McpSchema.CallToolResult answerWithSources(
            CollectingSseEmitter sink, String sessionId, Map<String, Object> extraFields) {
        String payload = sink.donePayload();
        int total = 0;
        if (payload != null && !payload.isBlank()) {
            try {
                JSONArray raw = JSON.parseObject(payload).getJSONArray("sources");
                total = raw == null ? 0 : raw.size();
            } catch (Exception ignored) {
                // 只影响「另有 N 条」这句，取不到就按已列出的条数说话
            }
        }
        // **主路径是按会话回读消息行**，不是解析 done 载荷：整包解析不可靠（fastjson2 的 parseObject
        // 与 parse 都会在 EOF 处抛 `illegal input, char U+001A`），不该让「答案可溯源」建立在它上面；
        // 消息行的 sources 列是本链路的权威记录，且与 done 同轮落库。
        List<Map<String, Object>> sources = sourcesFromSession(sessionId);
        if (sources.isEmpty()) {
            // 消息行还没落（半程轮/落库失败）时，退回载荷投影；再不行就按括号配平切
            sources = sourcesOf(payload);
            if (sources.isEmpty()) {
                log.info("[MCP] 本轮无来源（消息行与载荷都没有，session={}）", sessionId);
            }
        } else {
            total = Math.max(total, sources.size());
            // 主路径成功时也留痕：日志要能看出来源取自消息行还是载荷投影。
            log.info("[MCP] 本轮来源 {} 条（取自消息行 session={}）", sources.size(), sessionId);
        }
        String text = appendSourcesBlock(sink.answer(), sources, total);
        Map<String, Object> structured = new LinkedHashMap<>();
        if (extraFields != null){ structured.putAll(extraFields); }
        // 正文必须在这份里也有一份：只认 structuredContent 的客户端读不到 content 文本时，
        // 拿到的就是「只有 sessionId 和空 sources」——服务端明明答了，客户端看起来像没答。
        structured.put("answer", text);
        structured.put("sessionId", sessionId);
        structured.put("sources", sources);
        return McpSchema.CallToolResult.builder()
                .addTextContent(text)
                .structuredContent(structured)
                .build();
    }

    /**
     * 兜底取数：按会话读最近一条助手消息的 {@code sources} 列（与前端刷新后回显的是同一份）。
     *
     * <p>为什么能兜住：这一列在 {@code done} 之前就已落库（{@code TurnRecorder} 的落库缝与
     * done 事件同轮），所以"MCP 拿到回答"时它一定在。归属沿用本轮 visitor/client uid，
     * 不额外信任任何外部输入。
     */
    private List<Map<String, Object>> sourcesFromSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return List.of(); }
        try {
            Message msg = messageMapper.selectOne(new LambdaQueryWrapper<Message>()
                    .eq(Message::getSessionId, sessionId)
                    .eq(Message::getRole, "assistant")
                    .eq(Message::getDeleted, 0)
                    .orderByDesc(Message::getCreateTime)
                    .last("LIMIT 1"));
            if (msg == null || msg.getSources() == null || msg.getSources().isBlank()){ return List.of(); }
            return sourcesOf("{\"sources\":" + msg.getSources() + "}");
        } catch (Exception e) {
            log.warn("[MCP] 回退按会话取来源也失败（session={}）: {}", sessionId, e.getMessage());
            return List.of();
        }
    }

    private static McpSchema.CallToolResult ok(String text) {
        return McpSchema.CallToolResult.builder().addTextContent(text)
                .structuredContent(resultOf(text)).build();
    }

    /**
     * 只给正文文本用的结构化输出：与 {@code content} 同一份，别出现「一份有、一份空」——
     * 只认 {@code structuredContent} 的客户端读空的那份就会当成没结果。
     */
    private static Map<String, Object> resultOf(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("result", text == null ? "" : text);
        return m;
    }

    /**
     * 客户端 IP（MCP 调用审计落库用）：统一收口到 {@link com.wenqu.ai.util.ClientIp}。
     * 从 servletRequest 取直连地址交给同一套可信代理判定；拿不到直连地址时不信任 XFF（落 "unknown"）。
     */
    private static String clientIp(ServerRequest req) {
        String remote = "";
        try {
            var sr = req.servletRequest();
            if (sr != null){ remote = sr.getRemoteAddr(); }
        } catch (Exception ignore) {
            // 拿不到直连地址就按不可信处理：resolve 会拒绝 XFF、落 "unknown"
        }
        return com.wenqu.ai.util.ClientIp.resolve(req.headers().firstHeader("X-Forwarded-For"), remote);
    }

    private static String agentName(Agent agent) {
        return agent.getName() == null || agent.getName().isBlank() ? "未命名智能体" : agent.getName();
    }

    private static String text(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static String tokenPrefix(String token) {
        return token == null || token.length() < 6 ? "?" : token.substring(0, 6);
    }

    /** token → 稳定短摘要（派生访客 uid，不泄露 token 本身） */
    private static String digest(String token) {
        return Hashes.sha256HexPrefix(token, 16);
    }

    private static McpSchema.CallToolResult toolError(String message) {
        return McpSchema.CallToolResult.builder().addTextContent(message)
                .structuredContent(resultOf(message)).isError(Boolean.TRUE).build();
    }

    /** 纯 JSON 错误响应（未建立 MCP 会话时的失败，如 token 无效） */
    private static ServerResponse jsonError(HttpStatus status, String message) {
        return ServerResponse.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(JSON.toJSONString(Map.of("error", message)));
    }
}
