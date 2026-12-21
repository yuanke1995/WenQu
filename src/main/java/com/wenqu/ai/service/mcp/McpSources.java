package com.wenqu.ai.service.mcp;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.model.Message;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.chat.CollectingSseEmitter;

/**
 * MCP 回答来源投影与排版（从 {@link McpServerService} 抽出）。
 */
@Slf4j
final class McpSources {

    /**
     * 单次回答随附的来源条数上限。
     *
     * <p>来源清单是给外部客户端「核答案」用的，不是把检索结果整包倒出去——超出的条数在外发文本里
     * 以「另有 N 条未列出」交代，不静默截断（截断而不说，客户端会以为引用只有这些）。
     */
    private static final int MAX_SOURCES_OUT = 20;

    private McpSources() {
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
    static McpSchema.CallToolResult answerWithSources(McpServerService service, CollectingSseEmitter sink,
                                                       String sessionId, Map<String, Object> extraFields) {
        String payload = sink.donePayload();
        int total = totalOfPayload(payload);
        // **主路径是按会话回读消息行**，不是解析 done 载荷：整包解析不可靠（fastjson2 的 parseObject
        // 与 parse 都会在 EOF 处抛 `illegal input, char U+001A`），不该让「答案可溯源」建立在它上面；
        // 消息行的 sources 列是本链路的权威记录，且与 done 同轮落库。
        List<Map<String, Object>> sources = sourcesFromSession(service, sessionId);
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

    private static int totalOfPayload(String payload) {
        if (payload == null || payload.isBlank()){ return 0; }
        try {
            JSONArray raw = JSON.parseObject(payload).getJSONArray("sources");
            return raw == null ? 0 : raw.size();
        } catch (Exception ignored) {
            // 只影响「另有 N 条」这句，取不到就按已列出的条数说话
            return 0;
        }
    }

    /**
     * 兜底取数：按会话读最近一条助手消息的 {@code sources} 列（与前端刷新后回显的是同一份）。
     *
     * <p>为什么能兜住：这一列在 {@code done} 之前就已落库（{@code TurnRecorder} 的落库缝与
     * done 事件同轮），所以"MCP 拿到回答"时它一定在。归属沿用本轮 visitor/client uid，
     * 不额外信任任何外部输入。
     */
    private static List<Map<String, Object>> sourcesFromSession(McpServerService service, String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return List.of(); }
        try {
            Message msg = service.messageMapper().selectOne(new LambdaQueryWrapper<Message>()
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
        ParsedPayload parsed = parsePayload(donePayload);
        JSONArray arr = parsed.sources();
        if (arr == null) {
            Exception e = parsed.firstError() == null
                    ? new IllegalStateException("载荷无 sources") : parsed.firstError();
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
            if (s != null){ out.add(projectSource(s)); }
        }
        return out;
    }

    private static Map<String, Object> projectSource(JSONObject s) {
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
        return r;
    }

    private static ParsedPayload parsePayload(String donePayload) {
        JSONArray arr = null;
        Exception firstError = null;
        // 三个入口依次试。为什么不是一个：fastjson2 的 parseObject 会对**完全合法**的载荷在 EOF 处
        // 抛 `illegal input`。换入口是零成本的绕行，比继续猜它的解析器行为划算。
        for (int attempt = 0; attempt < 2 && arr == null; attempt++) {
            try {
                arr = extractSourcesFrom(parseAttempt(donePayload, attempt));
            } catch (Exception ex) {
                if (firstError == null){ firstError = ex; }
            }
        }
        return new ParsedPayload(arr, firstError);
    }

    private static Object parseAttempt(String donePayload, int attempt) {
        return attempt == 0 ? JSON.parseObject(donePayload) : JSON.parse(donePayload);
    }

    private static JSONArray extractSourcesFrom(Object parsed) {
        if (parsed instanceof JSONObject o){ return o.getJSONArray("sources"); }
        if (parsed instanceof Map<?, ?> m && m.get("sources") instanceof JSONArray a){ return a; }
        return null;
    }

    private record ParsedPayload(JSONArray sources, Exception firstError) {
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
                if (c == '\\') {
                    i++;
                    continue;
                }   // 跳过被转义的字符
                if (c == '"'){ inStr = false; }
                continue;
            }
            if (c == '"') {
                inStr = true;
                continue;
            }
            if (c == '[' || c == '{'){ depth++; }
            else if (c == ']' || c == '}') {
                depth--;
                if (depth == 0){ return parseBracketedArray(payload, start, i); }
            }
        }
        return null;
    }

    private static JSONArray parseBracketedArray(String payload, int start, int end) {
        try {
            JSONArray arr = JSON.parseArray(payload.substring(start, end + 1));
            log.info("[MCP] done 载荷整体非法，但已按括号配平切出 {} 条来源", arr.size());
            return arr;
        } catch (Exception e) {
            log.warn("[MCP] 切出的 sources 片段仍不可解析: {}", e.getMessage());
            return null;
        }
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
            appendSourceLine(sb, s);
        }
        if (total > sources.size()) {
            sb.append("（另有 ").append(total - sources.size()).append(" 条来源未列出）\n");
        }
        return sb.toString();
    }

    private static void appendSourceLine(StringBuilder sb, Map<String, Object> s) {
        String origin = McpRequestSupport.text(s.get("origin"));
        String where;
        if ("WEB".equals(origin)) {
            String site = McpRequestSupport.text(s.get("siteName"));
            where = (site.isEmpty() ? "联网" : "联网 · " + site) + " " + McpRequestSupport.text(s.get("url"));
        } else {
            String file = McpRequestSupport.text(s.get("fileName"));
            where = file.isEmpty() ? "知识库" : "知识库 · " + file;
        }
        String title = McpRequestSupport.text(s.get("title"));
        String type = sourceTypeLabel(McpRequestSupport.text(s.get("sourceType")));
        if (!type.isEmpty()){ where += " · " + type; }
        String score = s.get("score") == null ? "" : " · 相关度 " + s.get("score");
        sb.append("[").append(McpRequestSupport.text(s.get("ref"))).append("] ").append(where);
        if (!title.isEmpty()){ sb.append(" · ").append(title); }
        sb.append(score).append("\n");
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
}
