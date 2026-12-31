package com.wenqu.ai.service.mcp;

import java.util.List;
import java.util.Map;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.run.RunLiveControl;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.agents.AgentShareService;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * per-agent MCP 工具执行（从 {@link McpServerService} 抽出）：
 * 跑一次完整的问答流水线（复用 {@link ChatService#chat} 的游客模式），
 * 用 {@link CollectingSseEmitter} 收集完整回答后一次性返回（MCP 的 tools/call 是请求-响应语义）。
 */
final class McpAgentAsk {

    private McpAgentAsk() {
    }

    /**
     * 工具执行：外层 {@code audit} 统一落调用审计（每次外部调用一行，可回溯）。
     */
    static McpSchema.CallToolResult ask(McpServerService service, McpAgentEndpoint.Resolved r,
                                        McpTransportContext ctx, McpSchema.CallToolRequest call) {
        return McpAuditSupport.audit(service, new McpAuditSupport.AuditEntry(
                "agent", McpAgentEndpoint.toolName(r.agent()), r.owner().getUid(),
                "token:" + McpRequestSupport.tokenPrefix(r.share().getToken()), null, r.agent().getId(),
                McpRequestSupport.ipOf(ctx), () -> askBody(service, r, ctx, call)));
    }

    private static McpSchema.CallToolResult askBody(McpServerService service, McpAgentEndpoint.Resolved r,
                                                    McpTransportContext ctx, McpSchema.CallToolRequest call) {
        Map<String, Object> args = call.arguments() == null ? Map.of() : call.arguments();
        String question = McpRequestSupport.text(args.get("question"));
        McpSchema.CallToolResult invalid = validateQuestion(question);
        if (invalid != null){ return invalid; }
        McpSchema.CallToolResult limited = checkRateLimit(service, r, ctx);
        if (limited != null){ return limited; }
        SessionChoice choice = resolveSession(service, r, args);
        if (choice.error() != null){ return choice.error(); }
        return runAsk(service, r, question, choice.sessionId());
    }

    private static McpSchema.CallToolResult validateQuestion(String question) {
        if (question.isEmpty()) {
            return McpRequestSupport.toolError("参数 question 不能为空");
        }
        if (question.length() > McpRequestSupport.MAX_QUESTION_CHARS) {
            return McpRequestSupport.toolError("单条内容过长（最多 " + McpRequestSupport.MAX_QUESTION_CHARS + " 字）");
        }
        return null;
    }

    private static McpSchema.CallToolResult checkRateLimit(McpServerService service,
                                                           McpAgentEndpoint.Resolved r,
                                                           McpTransportContext ctx) {
        // 限频：IP 优先（同一端点被多客户端共享时互不影响），取不到 IP 时退回按 token 计
        String ip = McpRequestSupport.text(ctx.get(McpRequestSupport.CTX_IP));
        String limitKey = ip.isEmpty() ? "mcp:" + r.share().getToken() : "ip:" + ip;
        try {
            service.rateLimitService().checkRateLimit("chat", limitKey);
            return null;
        } catch (BizException e) {
            return McpRequestSupport.toolError(e.getMessage());
        }
    }

    private static SessionChoice resolveSession(McpServerService service, McpAgentEndpoint.Resolved r,
                                                Map<String, Object> args) {
        // 会话归属按端点派生：持有 token 的人可以续接本端点产生的会话（与游客分享同语义）
        String visitorUid = McpServerService.MCP_VISITOR_UID_PREFIX
                + McpRequestSupport.digest(r.share().getToken());
        String sessionId = McpRequestSupport.text(args.get("sessionId"));
        if (sessionId.isEmpty()) {
            return new SessionChoice(service.sessionService().createSession(visitorUid), null);
        }
        try {
            service.sessionService().assertOwned(sessionId, visitorUid);
            return new SessionChoice(sessionId, null);
        } catch (BizException e) {
            return new SessionChoice(null,
                    McpRequestSupport.toolError("sessionId 无效或不属于该端点"));
        }
    }

    private record SessionChoice(String sessionId, McpSchema.CallToolResult error) {
    }

    private static McpSchema.CallToolResult runAsk(McpServerService service, McpAgentEndpoint.Resolved r,
                                                   String question, String sessionId) {
        long timeoutMs = Math.max(30_000, ConfigDefaults.MCP_SERVER_TIMEOUT_MS);
        CollectingSseEmitter sink = new CollectingSseEmitter();
        AskContext ask = new AskContext(service, r, question, sessionId);
        try {
            return runChat(ask, timeoutMs, sink);
        } finally {
            // 收集型通道不触发 onCompletion，必须主动清登记，否则 RunLiveControl 的 ACTIVE_SSE 残留
            RunLiveControl.forgetSseChannel(sink);
        }
    }

    /** 一次 per-agent 提问的上下文（服务 + 端点解析结果 + 问题 + 会话）。 */
    private record AskContext(McpServerService service, McpAgentEndpoint.Resolved r,
                              String question, String sessionId) {
    }

    private static McpSchema.CallToolResult runChat(AskContext ask, long timeoutMs,
                                                    CollectingSseEmitter sink) {
        McpServerService service = ask.service();
        McpAgentEndpoint.Resolved r = ask.r();
        String sessionId = ask.sessionId();
        // guestMode=true：工具白名单收窄（知识检索+内置），身份按发布者装载。
        // MCP 授权名单与网页分享同一份：发布者在分享配置里勾了哪些 server，经本端点接入的
        // 外部客户端同样只在名单内获得 MCP 工具（预批语义与 ShareController 同口径）
        service.chatService().chat(ChatCommand.builder()
                .sessionId(sessionId).question(ask.question()).userId(r.owner().getUid())
                .userImages(List.of()).attachments(List.of()).skills(List.of())
                .agentId(r.agent().getId()).modelOverride(r.modelRef()).guestMode(true)
                .shareId(r.share().getId())
                .guestMcpServers(AgentShareService.guestMcpServersOf(r.share()))
                .quotaSubjectType("share").quotaSubjectId(r.share().getId())
                .build(), sink);
        if (!sink.awaitDone(timeoutMs)) {
            // 同上：客户端先判死，这一轮不能留给它自己跑完烧完（口径见 askPlatformBody）
            service.runRuntime().stopTurn(sessionId, r.owner().getUid());
            return McpRequestSupport.toolError("执行超时（" + timeoutMs / 1000 + " 秒），本轮已中止");
        }
        if (sink.lastError() != null && !sink.lastError().isBlank()) {
            return McpRequestSupport.toolError(sink.lastError());
        }
        String answer = sink.answer();
        if (answer.isBlank()) {
            return McpRequestSupport.toolError("本轮未产生回答内容");
        }
        // 正文里的 [N] 角标必须配上来源清单才有意义（见 sourcesOf 的说明）
        return McpSources.answerWithSources(service, sink, sessionId, null);
    }
}
