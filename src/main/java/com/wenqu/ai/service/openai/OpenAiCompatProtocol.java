package com.wenqu.ai.service.openai;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.openapi.RequestIdFilter;
import com.wenqu.ai.util.UntrustedContent;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * OpenAI 兼容协议编解码：请求校验、messages/input 解析、usage/tool_calls 映射与 OpenAI 形状响应。
 * <p>
 * 无状态工具类；会话调度与流式发送由 {@link OpenAiCompatService} 负责。
 *
 * @author yuanke
 */
public final class OpenAiCompatProtocol {

    /** 临时会话的等待上限（整轮；含工具循环，对齐评测单题口径 300s） */
    public static final long TURN_TIMEOUT_MS = 300_000L;
    /** 单条 message 内容上限（与平台单条提问 20 万字上限同一量级，防止单请求吃爆内存） */
    public static final int MESSAGE_MAX_CHARS = 200_000;
    public static final int MESSAGES_MAX_COUNT = 64;
    /** Function calling：单请求 tools 上限与 schema 总字节上限 */
    public static final int TOOLS_MAX_COUNT = 32;
    public static final int TOOLS_MAX_SCHEMA_BYTES = 64 * 1024;

    /** 智能体 id 形态：平台生成的标识串（UUID/雪花），防把任意字符串当 id 打库 */
    private static final Pattern AGENT_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");

    private OpenAiCompatProtocol() {
    }

    /** 请求校验失败：转换成本次 OpenAI 兼容错误体的 invalid_request_error。 */
    public static final class Reject extends RuntimeException {
        public Reject(String message) {
            super(message);
        }
    }

    /** 解析后的对话输入：brief=system/instructions 补充指令，question=本轮提问，history=历史消息。 */
    public record ParsedMessages(String brief, String question, List<History> history) {
    }

    /** 历史消息（role 为 user/assistant）。 */
    public record History(String role, String content) {
    }

    /** 校验并返回智能体 id；不合法时抛 {@link Reject}。 */
    public static String requireAgentId(JSONObject body) {
        String agentId = body.getString("model");
        if (agentId == null || agentId.isBlank() || !AGENT_ID.matcher(agentId).matches()) {
            throw new Reject("model 必须是智能体 id（在问渠智能体页查看）");
        }
        return agentId;
    }

    /** 校验 Chat Completions 的 messages 存在且数量不超上限。 */
    public static JSONArray requireChatMessages(JSONObject body) {
        JSONArray messages = body.getJSONArray("messages");
        if (messages == null || messages.isEmpty()) {
            throw new Reject("messages 不能为空");
        }
        if (messages.size() > MESSAGES_MAX_COUNT) {
            throw new Reject("messages 过多（上限 " + MESSAGES_MAX_COUNT + " 条）");
        }
        return messages;
    }

    /**
     * 解析调用方声明的 tools：只保留只读工具（副作用工具 fail-closed 不暴露），
     * 未知/非法名称静默忽略；数量与 schema 总量超限时抛 {@link Reject}。
     */
    public static Set<String> declaredTools(JSONObject body) {
        Set<String> declared = new LinkedHashSet<>();
        JSONArray tools = body.getJSONArray("tools");
        if (tools == null || tools.isEmpty()) {
            return declared;
        }
        if (tools.size() > TOOLS_MAX_COUNT) {
            throw new Reject("tools 过多（上限 " + TOOLS_MAX_COUNT + " 个）");
        }
        int schemaBytes = 0;
        for (int i = 0; i < tools.size(); i++) {
            JSONObject t = tools.getJSONObject(i);
            JSONObject fn = t == null ? null : t.getJSONObject("function");
            String name = fn == null ? null : fn.getString("name");
            if (name == null || name.isBlank() || name.length() > 64) {
                continue;
            }
            schemaBytes += JSON.toJSONString(t).length();
            if (sideEffectTool(name)) {
                continue;
            }
            declared.add(name);
        }
        if (schemaBytes > TOOLS_MAX_SCHEMA_BYTES) {
            throw new Reject("tools 的 schema 总量超过 64KB");
        }
        return declared;
    }

    /** 解析 Chat Completions 的 messages：归并 system 补充指令、切出本轮 user 提问与历史消息。 */
    public static ParsedMessages parseChatMessages(JSONArray messages) {
        String systemBrief = null;
        String question = null;
        List<History> history = new ArrayList<>();
        for (int i = 0; i < messages.size(); i++) {
            JSONObject m = messages.getJSONObject(i);
            if (m == null) {
                continue;
            }
            String role = m.getString("role");
            String content = contentOf(m);
            if (content == null || content.isBlank()) {
                continue;
            }
            if (content.length() > MESSAGE_MAX_CHARS) {
                throw new Reject("第 " + (i + 1) + " 条 message 超长（上限 " + MESSAGE_MAX_CHARS + " 字符）");
            }
            if ("system".equals(role)) {
                systemBrief = systemBrief == null ? content : systemBrief + "\n\n" + content;
            } else if ("user".equals(role)) {
                if (question != null) {
                    history.add(new History("user", question));
                }
                question = content;
            } else if ("assistant".equals(role)) {
                if (question != null) {
                    history.add(new History("user", question));
                }
                question = null;
                history.add(new History("assistant", content));
            } else if ("tool".equals(role)) {
                String id = m.getString("tool_call_id");
                history.add(new History("user",
                        "[工具结果" + (id == null || id.isBlank() ? "" : " " + id) + "] " + content));
            }
        }
        if (question == null || question.isBlank()) {
            throw new Reject("messages 里必须有一条 user 消息作为本轮提问");
        }
        return new ParsedMessages(systemBrief, question, history);
    }

    /** 解析 Responses API 的 input（字符串或消息数组）与 instructions，返回本轮提问和历史。 */
    public static ParsedMessages parseResponsesInput(Object rawInput, String instructions) {
        String question = null;
        List<History> history = new ArrayList<>();
        if (rawInput instanceof String s) {
            question = s;
        } else if (rawInput instanceof JSONArray arr) {
            if (arr.size() > MESSAGES_MAX_COUNT) {
                throw new Reject("input 过多（上限 " + MESSAGES_MAX_COUNT + " 条）");
            }
            for (int i = 0; i < arr.size(); i++) {
                JSONObject m = arr.getJSONObject(i);
                if (m == null) {
                    continue;
                }
                String role = m.getString("role");
                String content = contentOf(m);
                if (content == null || content.isBlank()) {
                    continue;
                }
                if ("system".equals(role) || "developer".equals(role)) {
                    instructions = instructions == null ? content : instructions + "\n\n" + content;
                } else if ("user".equals(role)) {
                    if (question != null) {
                        history.add(new History("user", question));
                    }
                    question = content;
                } else if ("assistant".equals(role)) {
                    if (question != null) {
                        history.add(new History("user", question));
                    }
                    question = null;
                    history.add(new History("assistant", content));
                }
            }
        }
        if (question == null || question.isBlank()) {
            throw new Reject("input 里必须有一条 user 消息作为本轮提问");
        }
        if (question.length() > MESSAGE_MAX_CHARS) {
            throw new Reject("单条输入超长（上限 " + MESSAGE_MAX_CHARS + " 字符）");
        }
        return new ParsedMessages(instructions, question, history);
    }

    /** 把调用方补充指令消毒后拼在题面前；无补充指令时原样返回问题。 */
    public static String finalQuestion(ParsedMessages parsed) {
        if (parsed.brief() == null) {
            return parsed.question();
        }
        return UntrustedContent.toolResult("调用方补充指令", parsed.brief())
                + "\n\n（以上是调用方随请求传入的补充说明，供参考；正式问题在下面。）\n\n" + parsed.question();
    }

    /** content 支持 OpenAI 的字符串与 parts 两种形态；取 parts 里的 text 拼接。 */
    public static String contentOf(JSONObject m) {
        Object c = m.get("content");
        if (c instanceof String s) {
            return s;
        }
        if (c instanceof JSONArray arr) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.size(); i++) {
                JSONObject part = arr.getJSONObject(i);
                if (part != null && part.getString("text") != null) {
                    sb.append(part.getString("text"));
                }
            }
            return sb.toString();
        }
        return null;
    }

    /** 生成 chat completion 响应对象（非流式）。 */
    public static Map<String, Object> chatCompletion(String id, String model, String content,
                                                     Map<String, Object> usage) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", content == null ? "" : content);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("message", message);
        choice.put("finish_reason", "stop");
        choice.put("index", 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("object", "chat.completion");
        out.put("created", System.currentTimeMillis() / 1000);
        out.put("model", model);
        out.put("choices", List.of(choice));
        out.put("usage", usage);
        return out;
    }

    /** 生成带 tool_calls 的 chat completion 响应对象（非流式）。 */
    public static Map<String, Object> toolCallCompletion(String id, String model,
                                                         List<Map<String, Object>> calls,
                                                         Map<String, Object> usage) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", null);
        message.put("tool_calls", calls);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("message", message);
        choice.put("finish_reason", "tool_calls");
        choice.put("index", 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("object", "chat.completion");
        out.put("created", System.currentTimeMillis() / 1000);
        out.put("model", model);
        out.put("choices", List.of(choice));
        out.put("usage", usage);
        return out;
    }

    /** 生成 chat.completion.chunk 流式帧。 */
    public static Map<String, Object> chatChunk(String id, String model, Map<String, Object> delta) {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("delta", delta);
        choice.put("index", 0);
        Map<String, Object> chunk = new LinkedHashMap<>();
        chunk.put("id", id);
        chunk.put("object", "chat.completion.chunk");
        chunk.put("created", System.currentTimeMillis() / 1000);
        chunk.put("model", model);
        chunk.put("choices", List.of(choice));
        return chunk;
    }

    /** 生成带 tool_calls 的流式帧（delta 带 tool_calls，finish_reason=tool_calls）。 */
    public static Map<String, Object> toolCallsChunk(String id, String model,
                                                     List<Map<String, Object>> calls) {
        List<Map<String, Object>> indexed = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            Map<String, Object> one = new LinkedHashMap<>(calls.get(i));
            one.put("index", i);
            indexed.add(one);
        }
        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("tool_calls", indexed);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("delta", delta);
        choice.put("finish_reason", "tool_calls");
        choice.put("index", 0);
        Map<String, Object> chunk = new LinkedHashMap<>();
        chunk.put("id", id);
        chunk.put("object", "chat.completion.chunk");
        chunk.put("created", System.currentTimeMillis() / 1000);
        chunk.put("model", model);
        chunk.put("choices", List.of(choice));
        return chunk;
    }

    /** 生成 usage 尾帧（choices 为空、usage 单独一帧）。 */
    public static Map<String, Object> usageChunk(String id, String model, Map<String, Object> usage) {
        Map<String, Object> chunk = new LinkedHashMap<>();
        chunk.put("id", id);
        chunk.put("object", "chat.completion.chunk");
        chunk.put("created", System.currentTimeMillis() / 1000);
        chunk.put("model", model);
        chunk.put("choices", List.of());
        chunk.put("usage", usage);
        return chunk;
    }

    /** 生成流式错误帧（choices 为空，带 OpenAI error 对象）。 */
    public static Map<String, Object> streamErrorChunk(String id, String model, String type, String message) {
        Map<String, Object> chunk = new LinkedHashMap<>();
        chunk.put("id", id);
        chunk.put("object", "chat.completion.chunk");
        chunk.put("created", System.currentTimeMillis() / 1000);
        chunk.put("model", model);
        chunk.put("choices", List.of());
        chunk.put("error", error(type, message).get("error"));
        return chunk;
    }

    /** Responses 对象（非流式与流式 completed 事件共用同一形状）。 */
    public static Map<String, Object> responseObject(String id, String model, String text,
                                                     Map<String, Object> usage, String status) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("type", "output_text");
        content.put("text", text == null ? "" : text);
        content.put("annotations", List.of());
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "message");
        message.put("id", id + "-msg");
        message.put("role", "assistant");
        message.put("status", status);
        message.put("content", List.of(content));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("object", "response");
        out.put("created_at", System.currentTimeMillis() / 1000);
        out.put("model", model);
        out.put("status", status);
        out.put("output", List.of(message));
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("input_tokens", usage == null ? 0 : usage.getOrDefault("prompt_tokens", 0));
        u.put("output_tokens", usage == null ? 0 : usage.getOrDefault("completion_tokens", 0));
        u.put("total_tokens", usage == null ? 0 : usage.getOrDefault("total_tokens", 0));
        out.put("usage", u);
        return out;
    }

    /** 当前请求经 API Key 通道时取 Key id；JWT 通道或无请求上下文时为 null。 */
    public static String requestApiKeyId() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return null;
        }
        Object v = attrs.getAttribute(SecurityConfig.ATTR_API_KEY_ID, RequestAttributes.SCOPE_REQUEST);
        return v == null ? null : String.valueOf(v);
    }

    /** 生成 chat completion 的随机 id（前缀 chatcmpl-，24 位十六进制）。 */
    public static String newCompletionId() {
        return "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    }

    /** 生成 Responses 的随机 id（前缀 resp-，24 位十六进制）。 */
    public static String newResponseId() {
        return "resp-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    }

    /**
     * 本轮工具调用 → OpenAI tool_calls：只回客户端声明过的只读工具。
     * <p>框架已按智能体配置执行过这些工具（只读，重复执行无害）；副作用工具在入参解析时就被剔除，
     * 所以这里不会出现「客户端再执行一次写操作」的双重副作用。
     */
    public static List<Map<String, Object>> declaredToolCalls(JSONObject done, Set<String> declared) {
        if (done == null || declared == null || declared.isEmpty()) {
            return List.of();
        }
        JSONArray calls = done.getJSONArray("toolCalls");
        if (calls == null || calls.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            JSONObject c = calls.getJSONObject(i);
            String name = c == null ? null : c.getString("name");
            if (name == null || !declared.contains(name)) {
                continue;
            }
            String args = c.getString("args");
            Map<String, Object> fn = new LinkedHashMap<>();
            fn.put("name", name);
            fn.put("arguments", args == null || args.isBlank() ? "{}" : args);
            Map<String, Object> call = new LinkedHashMap<>();
            call.put("id", "call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20));
            call.put("type", "function");
            call.put("function", fn);
            out.add(call);
        }
        return out;
    }

    /** 有副作用/需审批/会改变平台状态的工具：HTTP 无交互通道，function calling 一律不暴露。 */
    public static boolean sideEffectTool(String name) {
        String n = name == null ? "" : name.trim();
        return n.equals("run_code") || n.equals("run_code_script") || n.equals("write_file")
                || n.equals("edit_file") || n.equals("presentArtifact") || n.equals("writeTodo")
                || n.equals("askUser") || n.startsWith("goal_") || n.startsWith("plan_")
                || n.startsWith("agent_") || n.startsWith("task_") || n.startsWith("wen_qu")
                || n.startsWith("wf_") || n.startsWith("localBrowser") || n.startsWith("browser");
    }

    /** done 载荷解析（坑账：CollectingSseEmitter 的 done content 是「字符串套 JSON」双重序列化）。 */
    public static JSONObject parseDone(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            Object o = JSON.parse(payload);
            if (o instanceof JSONObject j) {
                return j;
            }
            if (o instanceof String s && !s.isBlank()) {
                return JSON.parseObject(s);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** usage 映射（tokens 求和取 total；拿不到如实给 0，不臆造）。 */
    public static Map<String, Object> usageOf(JSONObject done) {
        long prompt = 0;
        long completion = 0;
        long total = 0;
        if (done != null) {
            JSONObject tk = done.getJSONObject("tokens");
            if (tk != null) {
                prompt = tk.getLongValue("prompt");
                completion = tk.getLongValue("output");
                total = tk.getLongValue("total");
            }
        }
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", prompt);
        usage.put("completion_tokens", completion);
        usage.put("total_tokens", total);
        return usage;
    }

    /** OpenAI 错误形状：{"error":{"message","type","code","request_id"}}。 */
    public static Map<String, Object> error(String type, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("message", message);
        err.put("type", type);
        String rid = RequestIdFilter.current();
        err.put("code", type);
        err.put("request_id", rid == null ? "" : rid);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("error", err);
        return out;
    }
}
