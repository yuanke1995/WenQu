package com.wenqu.ai.service.mcp;

import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.mapper.McpCallLogMapper;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.mapper.UserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.agents.AgentShareService;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.chat.ChatService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserRoleService;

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
 * <b>实现要点</b>：传输用 {@code WebMvcStatelessServerTransport}（无状态 Streamable HTTP）——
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

    private final AgentShareService agentShareService;
    private final SessionService sessionService;
    private final ChatService chatService;
    /** 超时要把那一轮真的叫停（见 {@link McpPlatformAsk} 与 {@link McpAgentAsk} 的超时分支） */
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
        return McpAgentEndpointHandler.handle(this, request);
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
        return McpPlatformEndpointHandler.handle(this, request);
    }

    // ---- 协作者访问口（包内） ----

    AgentShareService agentShareService() {
        return agentShareService;
    }

    SessionService sessionService() {
        return sessionService;
    }

    ChatService chatService() {
        return chatService;
    }

    ChatRunRuntime runRuntime() {
        return runRuntime;
    }

    RateLimitService rateLimitService() {
        return rateLimitService;
    }

    ModelRegistryService modelRegistryService() {
        return modelRegistryService;
    }

    ConfigService configService() {
        return configService;
    }

    ApiKeyService apiKeyService() {
        return apiKeyService;
    }

    UserMapper userMapper() {
        return userMapper;
    }

    KnowledgeRetrievalTool knowledgeRetrievalTool() {
        return knowledgeRetrievalTool;
    }

    KnowledgeBaseService knowledgeBaseService() {
        return knowledgeBaseService;
    }

    AgentService agentService() {
        return agentService;
    }

    ResourceVisibilityService visibility() {
        return visibility;
    }

    McpCallLogMapper mcpCallLogMapper() {
        return mcpCallLogMapper;
    }

    MessageMapper messageMapper() {
        return messageMapper;
    }

    UserRoleService userRoleService() {
        return userRoleService;
    }
}
