package com.wenqu.ai.service.mcp;

import java.util.List;
import java.util.Map;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.run.RunLiveControl;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * 平台级 MCP 入口的提问工具（从 {@link McpServerService} 抽出）。
 */
final class McpPlatformAsk {

    /** 平台级入口的访客会话 uid 前缀（会话不进任何人的会话列表，但归属可追溯） */
    private static final String MCP_CLIENT_UID_PREFIX = "mcp-client:";

    private McpPlatformAsk() {
    }

    static McpSchema.CallToolResult askPlatform(McpServerService service, McpTransportContext ctx,
                                                McpSchema.CallToolRequest call) {
        ApiKey key = McpRequestSupport.apiKeyOf(ctx);
        String agentId = McpRequestSupport.text(McpRequestSupport.argsOf(call).get("agentId"));
        return McpAuditSupport.audit(service, new McpAuditSupport.AuditEntry(
                "platform", "wenqu_ask",
                McpRequestSupport.keyOwner(key), McpRequestSupport.keyRef(key),
                key == null ? null : key.getId(), agentId.isEmpty() ? null : agentId,
                McpRequestSupport.ipOf(ctx), () -> askPlatformBody(service, key, ctx, call)));
    }

    private static McpSchema.CallToolResult askPlatformBody(McpServerService service, ApiKey key,
                                                            McpTransportContext ctx,
                                                            McpSchema.CallToolRequest call) {
        Map<String, Object> args = McpRequestSupport.argsOf(call);
        String question = McpRequestSupport.text(args.get("question"));
        McpSchema.CallToolResult invalid = validateQuestion(question);
        if (invalid != null){ return invalid; }
        String agentId = McpRequestSupport.text(args.get("agentId"));
        String sessionId = McpRequestSupport.text(args.get("sessionId"));
        String ip = McpRequestSupport.text(ctx.get(McpRequestSupport.CTX_IP));
        McpSchema.CallToolResult limited = checkRateLimit(service, key, ip);
        if (limited != null){ return limited; }
        return McpIdentitySupport.withIdentity(service, key,
                () -> runAsIdentity(service, key, question, agentId, sessionId));
    }

    private static McpSchema.CallToolResult validateQuestion(String question) {
        if (question.isEmpty()){
            return McpRequestSupport.toolError("参数 question 不能为空");
        }
        if (question.length() > McpRequestSupport.MAX_QUESTION_CHARS) {
            return McpRequestSupport.toolError("单条内容过长（最多 " + McpRequestSupport.MAX_QUESTION_CHARS + " 字）");
        }
        return null;
    }

    private static McpSchema.CallToolResult checkRateLimit(McpServerService service, ApiKey key, String ip) {
        try {
            service.rateLimitService().checkRateLimit("chat",
                    ip.isEmpty() ? "mcp-key:" + key.getId() : "ip:" + ip);
            return null;
        } catch (BizException e) {
            return McpRequestSupport.toolError(e.getMessage());
        }
    }

    private static McpSchema.CallToolResult runAsIdentity(McpServerService service, ApiKey key,
                                                           String question, String agentId, String sessionId) {
        if (!agentId.isEmpty() && !McpIdentitySupport.visibleAgentIds(service).contains(agentId)) {
            return McpRequestSupport.toolError("agentId 不存在或不可用（用 wenqu_list_agents 查看）");
        }
        // 会话挂在独立 uid 下：不污染调用者自己的会话列表，归属仍可追溯
        String owner = MCP_CLIENT_UID_PREFIX + key.getCreatedBy();
        SessionChoice choice = resolveSession(service, owner, sessionId);
        if (choice.error() != null){ return choice.error(); }
        return runAsk(service, key, question, agentId, choice.sessionId());
    }

    private static SessionChoice resolveSession(McpServerService service, String owner, String sessionId) {
        if (sessionId.isEmpty()) {
            return new SessionChoice(service.sessionService().createSession(owner), null);
        }
        try {
            service.sessionService().assertOwned(sessionId, owner);
            return new SessionChoice(sessionId, null);
        } catch (BizException e) {
            return new SessionChoice(null, McpRequestSupport.toolError("sessionId 无效或不属于该 Key"));
        }
    }

    private record SessionChoice(String sessionId, McpSchema.CallToolResult error) {
    }

    private static McpSchema.CallToolResult runAsk(McpServerService service, ApiKey key,
                                                   String question, String agentId, String sessionId) {
        long timeoutMs = Math.max(30_000, ConfigDefaults.MCP_SERVER_TIMEOUT_MS);
        CollectingSseEmitter sink = new CollectingSseEmitter();
        AskContext ask = new AskContext(service, key, question, agentId, sessionId);
        try {
            return runChat(ask, timeoutMs, sink);
        } finally {
            RunLiveControl.forgetSseChannel(sink);
        }
    }

    /** 一次平台级提问的上下文（服务 + API Key + 问题 + 智能体 + 会话）。 */
    private record AskContext(McpServerService service, ApiKey key, String question,
                              String agentId, String sessionId) {
    }

    private static McpSchema.CallToolResult runChat(AskContext ask, long timeoutMs,
                                                    CollectingSseEmitter sink) {
        McpServerService service = ask.service();
        ApiKey key = ask.key();
        String sessionId = ask.sessionId();
        // 非游客模式：身份与网页问答完全一致（智能体、个人技能、个人 MCP、工具开关等按本人配置）
        service.chatService().chat(ChatCommand.builder()
                .sessionId(sessionId).question(ask.question()).userId(key.getCreatedBy())
                .userImages(List.of()).attachments(List.of()).skills(List.of())
                .agentId(ask.agentId().isEmpty() ? null : ask.agentId()).modelOverride("")
                .quotaSubjectType("api_key").quotaSubjectId(key.getId())
                .build(), sink);
        if (!sink.awaitDone(timeoutMs)) {
            // 外部客户端的耐心比这里短（MCP TypeScript 客户端默认 60s，且进度通知不延长它），
            // 它先判死而这一轮还在流水线里跑——不叫停就是把一整轮的 token 烧在没人等的回答上。
            service.runRuntime().stopTurn(sessionId, key.getCreatedBy());
            return McpRequestSupport.toolError("执行超时（" + timeoutMs / 1000 + " 秒），本轮已中止");
        }
        if (sink.lastError() != null && !sink.lastError().isBlank()) {
            return McpRequestSupport.toolError(sink.lastError());
        }
        String answer = sink.answer();
        if (answer.isBlank()){ return McpRequestSupport.toolError("本轮未产生回答内容"); }
        // 与 per-agent 端点同一口径：文本附可读来源清单，结构化输出带 sources
        return McpSources.answerWithSources(service, sink, sessionId, null);
    }
}
