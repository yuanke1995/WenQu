package com.wenqu.ai.service.openai;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.service.AgentService;
import com.wenqu.ai.service.ApiKeyService;
import com.wenqu.ai.service.ChatService;
import com.wenqu.ai.service.CollectingSseEmitter;
import com.wenqu.ai.service.MessageWrite;
import com.wenqu.ai.service.RateLimitService;
import com.wenqu.ai.service.SessionService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * OpenAI 兼容端点的编排层：请求校验、鉴权/限频、临时会话生命周期、问答执行与真流式收尾。
 * <p>
 * 协议编解码（请求解析、OpenAI 响应形状、usage/tool_calls 映射）在
 * {@link OpenAiCompatProtocol}，SSE 帧写出在 {@link OpenAiCompatStreamWriter}；
 * {@code OpenAiCompatController} 只做 HTTP 路由。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenAiCompatService {

    private final ChatService chatService;
    private final SessionService sessionService;
    private final AgentService agentService;
    private final RateLimitService rateLimitService;
    private final ApiKeyService apiKeyService;

    /**
     * 一次问答执行的上下文（同步/流式共用）：agentId/uid 用于日志与命令，
     * declaredTools 仅 Chat Completions 用，responseId 仅 Responses 用。
     */
    private record Turn(String agentId, String sessionId, String uid, String apiKeyId, String question,
                        long start, Set<String> declaredTools, String responseId) {
    }

    /** Chat Completions：解析校验 → 身份闸 → 临时会话落历史 → 同步或真流式执行。 */
    public ResponseEntity<?> chatCompletions(JSONObject body) {
        long start = System.currentTimeMillis();
        String agentId;
        JSONArray messages;
        Set<String> declaredTools;
        boolean stream;
        try {
            agentId = OpenAiCompatProtocol.requireAgentId(body);
            messages = OpenAiCompatProtocol.requireChatMessages(body);
            declaredTools = OpenAiCompatProtocol.declaredTools(body);
            stream = Boolean.TRUE.equals(body.getBoolean("stream"));
        } catch (OpenAiCompatProtocol.Reject e) {
            return bad(e.getMessage());
        }
        String uid = RequestUser.uid();
        String apiKeyId = apiKeyIdOf();
        // scope 闸（Key 通道）：问答能力需 chat scope；登录态不受 scope 约束
        apiKeyService.requireScope(apiKeyId, ApiKeyService.SCOPE_CHAT);
        rateLimitService.checkRateLimit("chat", uid);
        // 智能体可见性：与 agent/available 同一口径，不可见一律 404（不泄露存在性）
        if (agentService.resolveForTurn(agentId, null) == null) {
            return errorResponse(404, "not_found", "model 不存在或不可用");
        }
        OpenAiCompatProtocol.ParsedMessages parsed;
        try {
            parsed = OpenAiCompatProtocol.parseChatMessages(messages);
        } catch (OpenAiCompatProtocol.Reject e) {
            return bad(e.getMessage());
        }
        String finalQuestion = OpenAiCompatProtocol.finalQuestion(parsed);
        String sessionId = sessionService.createTempSession(uid);
        Turn turn = new Turn(agentId, sessionId, uid, apiKeyId, finalQuestion, start, declaredTools, null);
        try {
            appendHistory(sessionId, parsed.history());
            if (stream) {
                return streamChat(turn);
            }
            return syncChat(turn);
        } catch (BizException e) {
            return bad(e.getMessage());
        } catch (Exception e) {
            log.error("[OPENAI-COMPAT] 调用失败: agent={} uid={} : {}", agentId, uid, e.getMessage(), e);
            return errorResponse(500, "api_error", "调用失败：" + e.getMessage());
        } finally {
            // 临时会话跑完即删（评测线同一先例）：软删留审计痕迹，历史接口不可见。
            // 流式分支的会话由后台收尾线程删除（此处不能提前删，否则整轮落库时会话已不在）
            if (!stream) {
                deleteSessionQuietly(uid, sessionId);
            }
            log.info("[OPENAI-COMPAT] 完成: agent={} uid={} key={} stream={} 耗时={}ms",
                    agentId, uid, apiKeyId == null ? "-" : apiKeyId, stream, System.currentTimeMillis() - start);
        }
    }

    /** Responses API：解析校验 → 身份闸 → 临时会话落历史 → 同步或真流式执行。 */
    public ResponseEntity<?> responses(JSONObject body) {
        long start = System.currentTimeMillis();
        String agentId;
        Object rawInput;
        try {
            agentId = OpenAiCompatProtocol.requireAgentId(body);
            rawInput = body.get("input");
            if (rawInput == null) {
                return bad("input 不能为空");
            }
        } catch (OpenAiCompatProtocol.Reject e) {
            return bad(e.getMessage());
        }
        String uid = RequestUser.uid();
        String apiKeyId = apiKeyIdOf();
        // scope 闸（Key 通道）：Responses 与 chat/completions 同属问答能力
        apiKeyService.requireScope(apiKeyId, ApiKeyService.SCOPE_CHAT);
        rateLimitService.checkRateLimit("chat", uid);
        if (agentService.resolveForTurn(agentId, null) == null) {
            return errorResponse(404, "not_found", "model 不存在或不可用");
        }
        OpenAiCompatProtocol.ParsedMessages parsed;
        try {
            parsed = OpenAiCompatProtocol.parseResponsesInput(rawInput, body.getString("instructions"));
        } catch (OpenAiCompatProtocol.Reject e) {
            return bad(e.getMessage());
        }
        String finalQuestion = OpenAiCompatProtocol.finalQuestion(parsed);
        boolean stream = Boolean.TRUE.equals(body.getBoolean("stream"));
        String sessionId = sessionService.createTempSession(uid);
        Turn turn = new Turn(agentId, sessionId, uid, apiKeyId, finalQuestion, start, Set.of(),
                OpenAiCompatProtocol.newResponseId());
        try {
            appendHistory(sessionId, parsed.history());
            if (stream) {
                return streamResponses(turn);
            }
            return syncResponses(turn);
        } catch (BizException e) {
            return bad(e.getMessage());
        } catch (Exception e) {
            log.error("[OPENAI-COMPAT] responses 失败: agent={} uid={} : {}", agentId, uid, e.getMessage(), e);
            return errorResponse(500, "api_error", "调用失败：" + e.getMessage());
        } finally {
            if (!stream) {
                deleteSessionQuietly(uid, sessionId);
            }
            log.info("[OPENAI-COMPAT] responses 完成: agent={} uid={} stream={} 耗时={}ms",
                    agentId, uid, stream, System.currentTimeMillis() - start);
        }
    }

    /** Chat Completions 非流式：收集完整回答后按 OpenAI chat.completion 返回（或 tool_calls）。 */
    private ResponseEntity<?> syncChat(Turn turn) {
        CollectingSseEmitter sink = new CollectingSseEmitter();
        try {
            chatService.chat(command(turn), sink);
            ResponseEntity<?> failure = syncFailure(sink);
            if (failure != null) {
                return failure;
            }
            JSONObject done = OpenAiCompatProtocol.parseDone(sink.donePayload());
            String content = done == null || done.getString("finalContent") == null
                    ? sink.answer() : done.getString("finalContent");
            Map<String, Object> usage = OpenAiCompatProtocol.usageOf(done);
            List<Map<String, Object>> declaredCalls =
                    OpenAiCompatProtocol.declaredToolCalls(done, turn.declaredTools());
            String completionId = OpenAiCompatProtocol.newCompletionId();
            if (!declaredCalls.isEmpty()) {
                return ResponseEntity.ok(OpenAiCompatProtocol.toolCallCompletion(
                        completionId, turn.agentId(), declaredCalls, usage));
            }
            return ResponseEntity.ok(OpenAiCompatProtocol.chatCompletion(
                    completionId, turn.agentId(), content, usage));
        } finally {
            // 收集型通道不触发 onCompletion，必须主动清登记（评测线同一坑账）
            ChatRunRuntime.forgetSseChannel(sink);
        }
    }

    /** Chat Completions 真增量流式：先返回通道，正文 token 到达即转发，结束后补 usage 与 [DONE]。 */
    private ResponseEntity<?> streamChat(Turn turn) {
        CollectingSseEmitter sink = new CollectingSseEmitter();
        String completionId = OpenAiCompatProtocol.newCompletionId();
        SseEmitter out = new SseEmitter(OpenAiCompatProtocol.TURN_TIMEOUT_MS);
        try {
            OpenAiCompatStreamWriter.sendChatChunk(out, completionId, turn.agentId(),
                    OpenAiCompatStreamWriter.delta("role", "assistant"));
        } catch (Exception e) {
            out.completeWithError(e);
            return streamingResponse(out);
        }
        sink.forwardTokens(text -> forwardChatToken(out, completionId, turn.agentId(), text));
        try {
            chatService.chat(command(turn), sink);
        } catch (BizException e) {
            OpenAiCompatStreamWriter.sendStreamError(out, completionId, turn.agentId(),
                    "invalid_request_error", e.getMessage());
            finishStream(sink, turn);
            return streamingResponse(out);
        } catch (Exception e) {
            OpenAiCompatStreamWriter.sendStreamError(out, completionId, turn.agentId(),
                    "api_error", "调用失败：" + e.getMessage());
            finishStream(sink, turn);
            return streamingResponse(out);
        }
        CompletableFuture.runAsync(() -> completeChatStream(out, sink, turn, completionId));
        return streamingResponse(out);
    }

    /** 后台等待 Chat Completions 整轮结束，发送 tool_calls/usage/[DONE] 或错误帧后收尾。 */
    private void completeChatStream(SseEmitter out, CollectingSseEmitter sink, Turn turn, String completionId) {
        try {
            boolean timeout = !sink.awaitDone(OpenAiCompatProtocol.TURN_TIMEOUT_MS);
            if (timeout) {
                OpenAiCompatStreamWriter.sendStreamError(out, completionId, turn.agentId(), "timeout",
                        "回答超时（" + OpenAiCompatProtocol.TURN_TIMEOUT_MS / 1000 + " 秒）未完成");
            } else if (sink.lastError() != null && !sink.lastError().isBlank()) {
                OpenAiCompatStreamWriter.sendStreamError(out, completionId, turn.agentId(), "api_error",
                        "执行失败：" + sink.lastError());
            } else {
                JSONObject done = OpenAiCompatProtocol.parseDone(sink.donePayload());
                List<Map<String, Object>> calls =
                        OpenAiCompatProtocol.declaredToolCalls(done, turn.declaredTools());
                if (!calls.isEmpty()) {
                    OpenAiCompatStreamWriter.sendToolCallsChunk(out, completionId, turn.agentId(), calls);
                } else {
                    OpenAiCompatStreamWriter.sendChatChunk(out, completionId, turn.agentId(), Map.of());
                }
                OpenAiCompatStreamWriter.sendUsageChunk(out, completionId, turn.agentId(),
                        OpenAiCompatProtocol.usageOf(done));
                OpenAiCompatStreamWriter.sendDone(out);
                out.complete();
            }
        } catch (Exception e) {
            OpenAiCompatStreamWriter.completeWithErrorQuietly(out, e);
        } finally {
            finishStream(sink, turn);
        }
    }

    /** 转发正文增量帧给流式客户端；发送失败（客户端断开）不中断本轮。 */
    private void forwardChatToken(SseEmitter out, String completionId, String agentId, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        try {
            OpenAiCompatStreamWriter.sendChatChunk(out, completionId, agentId,
                    OpenAiCompatStreamWriter.delta("content", text));
        } catch (Exception ignored) {
            // 客户端断开：本轮继续跑完并落审计（收集型通道不参与断线中止语义）
        }
    }

    /** Responses API 非流式：返回 response 对象。 */
    private ResponseEntity<?> syncResponses(Turn turn) {
        CollectingSseEmitter sink = new CollectingSseEmitter();
        chatService.chat(command(turn), sink);
        ResponseEntity<?> failure = syncFailure(sink);
        if (failure != null) {
            return failure;
        }
        JSONObject done = OpenAiCompatProtocol.parseDone(sink.donePayload());
        String content = done == null || done.getString("finalContent") == null
                ? sink.answer() : done.getString("finalContent");
        return ResponseEntity.ok().body(OpenAiCompatProtocol.responseObject(
                turn.responseId(), turn.agentId(), content, OpenAiCompatProtocol.usageOf(done), "completed"));
    }

    /** Responses API 真增量流式：response.created → output_text.delta → response.completed。 */
    private ResponseEntity<?> streamResponses(Turn turn) {
        CollectingSseEmitter sink = new CollectingSseEmitter();
        SseEmitter out = new SseEmitter(OpenAiCompatProtocol.TURN_TIMEOUT_MS);
        try {
            OpenAiCompatStreamWriter.sendResponseEvent(out, "response.created", Map.of(
                    "type", "response.created",
                    "response", OpenAiCompatProtocol.responseObject(turn.responseId(), turn.agentId(), "",
                            null, "in_progress")));
        } catch (Exception e) {
            out.completeWithError(e);
            return streamingResponse(out);
        }
        sink.forwardTokens(text -> forwardResponseToken(out, turn, text));
        try {
            chatService.chat(command(turn), sink);
        } catch (Exception e) {
            OpenAiCompatStreamWriter.sendResponseEventSilently(out, "response.failed", Map.of(
                    "type", "response.failed",
                    "response", OpenAiCompatProtocol.responseObject(turn.responseId(), turn.agentId(), "",
                            null, "failed")));
            finishStream(sink, turn);
            return streamingResponse(out);
        }
        CompletableFuture.runAsync(() -> completeResponsesStream(out, sink, turn));
        return streamingResponse(out);
    }

    /** 转发 Responses 的 output_text.delta 事件；客户端断开不中断本轮。 */
    private void forwardResponseToken(SseEmitter out, Turn turn, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        try {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("type", "response.output_text.delta");
            d.put("item_id", turn.responseId() + "-msg");
            d.put("output_index", 0);
            d.put("content_index", 0);
            d.put("delta", text);
            OpenAiCompatStreamWriter.sendResponseEvent(out, "response.output_text.delta", d);
        } catch (Exception ignored) {
            // 客户端断开：本轮继续跑完并落审计
        }
    }

    /** 后台等待 Responses 整轮结束，发送 response.completed 或 response.failed 后收尾。 */
    private void completeResponsesStream(SseEmitter out, CollectingSseEmitter sink, Turn turn) {
        try {
            boolean timeout = !sink.awaitDone(OpenAiCompatProtocol.TURN_TIMEOUT_MS);
            if (timeout || (sink.lastError() != null && !sink.lastError().isBlank())) {
                OpenAiCompatStreamWriter.sendResponseEvent(out, "response.failed", Map.of(
                        "type", "response.failed",
                        "response", OpenAiCompatProtocol.responseObject(turn.responseId(), turn.agentId(), "",
                                null, "failed")));
            } else {
                JSONObject done = OpenAiCompatProtocol.parseDone(sink.donePayload());
                String text = done == null || done.getString("finalContent") == null
                        ? sink.answer() : done.getString("finalContent");
                OpenAiCompatStreamWriter.sendResponseEvent(out, "response.completed", Map.of(
                        "type", "response.completed",
                        "response", OpenAiCompatProtocol.responseObject(turn.responseId(), turn.agentId(), text,
                                OpenAiCompatProtocol.usageOf(done), "completed")));
                out.complete();
            }
        } catch (Exception e) {
            OpenAiCompatStreamWriter.completeWithErrorQuietly(out, e);
        } finally {
            finishStream(sink, turn);
        }
    }

    /** 同步路径超时/执行错误转 OpenAI 错误响应；无错误返回 null。 */
    private ResponseEntity<?> syncFailure(CollectingSseEmitter sink) {
        if (!sink.awaitDone(OpenAiCompatProtocol.TURN_TIMEOUT_MS)) {
            return errorResponse(504, "timeout",
                    "回答超时（" + OpenAiCompatProtocol.TURN_TIMEOUT_MS / 1000 + " 秒）未完成");
        }
        if (sink.lastError() != null && !sink.lastError().isBlank()) {
            return errorResponse(502, "api_error", "执行失败：" + sink.lastError());
        }
        return null;
    }

    /** 流式收尾：注销通道登记 + 删临时会话 + 留一条完成日志（与同步路径同一口径）。 */
    private void finishStream(CollectingSseEmitter sink, Turn turn) {
        ChatRunRuntime.forgetSseChannel(sink);
        deleteSessionQuietly(turn.uid(), turn.sessionId());
        log.info("[OPENAI-COMPAT] 流式完成: agent={} uid={} key={} 耗时={}ms",
                turn.agentId(), turn.uid(), turn.apiKeyId() == null ? "-" : turn.apiKeyId(),
                System.currentTimeMillis() - turn.start());
    }

    /** 把历史逐条落临时会话，本轮按正常问答管线跑。 */
    private void appendHistory(String sessionId, List<OpenAiCompatProtocol.History> history) {
        for (OpenAiCompatProtocol.History h : history) {
            sessionService.appendMessage(MessageWrite.builder()
                    .sessionId(sessionId).role(h.role()).content(h.content()).build());
        }
    }

    /** 构造本轮问答命令（与网页问答同一管线，临时会话无图片/附件/技能）。 */
    private ChatCommand command(Turn turn) {
        return ChatCommand.of(turn.sessionId(), turn.question(), turn.uid())
                .userImages(List.of()).attachments(List.of()).skills(List.of())
                .agentId(turn.agentId())
                .apiKey(turn.apiKeyId() != null)
                .apiKeyId(turn.apiKeyId())
                .build();
    }

    /** 临时会话软删；清理失败不覆盖主流程结果。 */
    private void deleteSessionQuietly(String uid, String sessionId) {
        try {
            sessionService.deleteSession(uid, sessionId);
        } catch (Exception ignored) {
        }
    }

    /** 当前请求经 API Key 通道时取 Key id；JWT 通道为 null。 */
    private String apiKeyIdOf() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return null;
        }
        Object v = attrs.getAttribute(SecurityConfig.ATTR_API_KEY_ID, RequestAttributes.SCOPE_REQUEST);
        return v == null ? null : String.valueOf(v);
    }

    private ResponseEntity<?> bad(String message) {
        return errorResponse(400, "invalid_request_error", message);
    }

    private ResponseEntity<?> errorResponse(int status, String type, String message) {
        return ResponseEntity.status(status).body(OpenAiCompatProtocol.error(type, message));
    }

    private ResponseEntity<?> streamingResponse(SseEmitter out) {
        return ResponseEntity.ok().header("X-Accel-Buffering", "no").body(out);
    }
}
