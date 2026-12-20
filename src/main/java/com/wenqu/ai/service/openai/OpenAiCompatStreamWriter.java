package com.wenqu.ai.service.openai;

import com.alibaba.fastjson2.JSON;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容端点的 SSE 帧写出：只负责把协议对象序列化并写入 {@link SseEmitter}，
 * 不参与会话编排与状态机（由 {@link OpenAiCompatService} 驱动）。
 *
 * @author yuanke
 */
public final class OpenAiCompatStreamWriter {

    private OpenAiCompatStreamWriter() {
    }

    /** 构造单个 delta 字段（role/content 等）。 */
    public static Map<String, Object> delta(String key, String value) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put(key, value);
        return d;
    }

    /** 写一帧 chat.completion.chunk。 */
    public static void sendChatChunk(SseEmitter out, String id, String model, Map<String, Object> delta)
            throws Exception {
        out.send(SseEmitter.event().data(JSON.toJSONString(OpenAiCompatProtocol.chatChunk(id, model, delta))));
    }

    /** 写一帧带 tool_calls 的流式帧。 */
    public static void sendToolCallsChunk(SseEmitter out, String id, String model,
                                          List<Map<String, Object>> calls) throws Exception {
        out.send(SseEmitter.event().data(JSON.toJSONString(OpenAiCompatProtocol.toolCallsChunk(id, model, calls))));
    }

    /** 写 usage 尾帧。 */
    public static void sendUsageChunk(SseEmitter out, String id, String model, Map<String, Object> usage)
            throws Exception {
        out.send(SseEmitter.event().data(JSON.toJSONString(OpenAiCompatProtocol.usageChunk(id, model, usage))));
    }

    /** 写流式结束标记 [DONE]。 */
    public static void sendDone(SseEmitter out) throws Exception {
        out.send(SseEmitter.event().data("[DONE]"));
    }

    /** 写流式错误帧：OpenAI 客户端按 error 字段分流，不再补 [DONE]。 */
    public static void sendStreamError(SseEmitter out, String id, String model, String type, String message) {
        try {
            Map<String, Object> chunk = OpenAiCompatProtocol.streamErrorChunk(id, model, type, message);
            out.send(SseEmitter.event().data(JSON.toJSONString(chunk)));
            out.complete();
        } catch (Exception e) {
            completeWithErrorQuietly(out, e);
        }
    }

    /** 写 Responses API 命名事件（event 名 + JSON data）。 */
    public static void sendResponseEvent(SseEmitter out, String event, Map<String, Object> data) throws Exception {
        out.send(SseEmitter.event().name(event).data(JSON.toJSONString(data)));
    }

    /** 写 Responses API 命名事件并结束通道。 */
    public static void sendResponseEventSilently(SseEmitter out, String event, Map<String, Object> data) {
        try {
            sendResponseEvent(out, event, data);
            out.complete();
        } catch (Exception e) {
            completeWithErrorQuietly(out, e);
        }
    }

    /** 客户端已完成/断开后的收尾失败静默忽略。 */
    public static void completeWithErrorQuietly(SseEmitter out, Exception e) {
        try {
            out.completeWithError(e);
        } catch (Exception ignored) {
        }
    }
}
