package com.wenqu.ai.service.mcp;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.util.Hashes;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.transport.ServerTransportSecurityException;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.service.config.ConfigService;

/**
 * MCP 端点的请求辅助（请求头校验、凭据提取、结果塑形；从 {@link McpServerService} 抽出）。
 */
final class McpRequestSupport {

    /** 传输上下文 key：分享 token */
    static final String CTX_TOKEN = "wenqu.mcp.token";
    /** 传输上下文 key：客户端 IP（限频用） */
    static final String CTX_IP = "wenqu.mcp.ip";
    /** 传输上下文 key：平台级入口解析出的 API Key 记录 */
    static final String CTX_API_KEY = "wenqu.mcp.apiKey";
    /** 单条提问长度上限（与游客对话同口径） */
    static final int MAX_QUESTION_CHARS = 8000;
    /** Origin 未配置允许列表时放行的回环主机（本地自部署/本机客户端） */
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private McpRequestSupport() {
    }

    /** 传输上下文里的调用者 IP */
    static String ipOf(McpTransportContext ctx) {
        return text(ctx.get(CTX_IP));
    }

    /** 平台级 Key 的归属 uid（Key 在 handlePlatform 已验真，这里防御性取值） */
    static String keyOwner(ApiKey key) {
        return key == null || key.getCreatedBy() == null ? "" : key.getCreatedBy();
    }

    /** 平台级 Key 的审计指代：key:{id}（不落明文 Key，ID 足以与管理页对上号） */
    static String keyRef(ApiKey key) {
        return key == null ? "" : "key:" + key.getId();
    }

    /**
     * Origin 校验（MCP 规范要求 HTTP 传输防 DNS rebinding）：
     * 无 Origin（Claude/Cursor 等本地进程客户端）直接放行；配置了允许列表则逐个比对，
     * 未配置时只允许回环地址（浏览器脚本跨域打到本机的场景仍可用）。
     */
    static void validateHeaders(ConfigService configService, Map<String, List<String>> headers)
            throws ServerTransportSecurityException {
        String origin = originOf(headers);
        if (origin == null || origin.isBlank()){ return; }// 非浏览器客户端
        String raw = configService.get("mcp.server.allowedOrigins");
        if (raw != null && !raw.isBlank()) {
            checkAllowedOrigin(raw, origin);
            return;
        }
        String host = originHost(origin);
        if (!LOOPBACK_HOSTS.contains(host)) {
            throw new ServerTransportSecurityException(403,
                    "Origin " + origin + " 不在允许列表内（可配置 mcp.server.allowedOrigins）");
        }
    }

    private static String originOf(Map<String, List<String>> headers) {
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase("origin") && !e.getValue().isEmpty()) {
                return e.getValue().get(0);
            }
        }
        return null;
    }

    private static void checkAllowedOrigin(String raw, String origin)
            throws ServerTransportSecurityException {
        for (String allowed : raw.split(",")) {
            String a = allowed.trim();
            if (!a.isEmpty() && a.equals(origin)){ return; }
        }
        throw new ServerTransportSecurityException(403, "Origin 不在允许列表内: " + origin);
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

    /** 请求头里的凭据：Authorization: Bearer &lt;key&gt; 优先，其次 X-Api-Key（与内部 API Key 口径一致） */
    static String credential(ServerRequest req) {
        String auth = req.headers().firstHeader("Authorization");
        if (auth != null && auth.length() > 7 && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        String x = req.headers().firstHeader("X-Api-Key");
        return x == null ? "" : x.trim();
    }

    static ApiKey apiKeyOf(McpTransportContext ctx) {
        Object v = ctx.get(CTX_API_KEY);
        return v instanceof ApiKey k ? k : null;
    }

    static Map<String, Object> argsOf(McpSchema.CallToolRequest call) {
        return call.arguments() == null ? Map.of() : call.arguments();
    }

    static Integer toInt(Object v) {
        try {
            return v == null ? null : Integer.valueOf(String.valueOf(v).trim());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 客户端 IP（MCP 调用审计落库用）：统一收口到 {@link com.wenqu.ai.util.ClientIp}。
     * 从 servletRequest 取直连地址交给同一套可信代理判定；拿不到直连地址时不信任 XFF（落 "unknown"）。
     */
    static String clientIp(ServerRequest req) {
        String remote = "";
        try {
            var sr = req.servletRequest();
            if (sr != null){ remote = sr.getRemoteAddr(); }
        } catch (Exception ignore) {
            // 拿不到直连地址就按不可信处理：resolve 会拒绝 XFF、落 "unknown"
        }
        return com.wenqu.ai.util.ClientIp.resolve(req.headers().firstHeader("X-Forwarded-For"), remote);
    }

    static String text(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    static String tokenPrefix(String token) {
        return token == null || token.length() < 6 ? "?" : token.substring(0, 6);
    }

    /** token → 稳定短摘要（派生访客 uid，不泄露 token 本身） */
    static String digest(String token) {
        return Hashes.sha256HexPrefix(token, 16);
    }

    static McpSchema.CallToolResult ok(String text) {
        return McpSchema.CallToolResult.builder().addTextContent(text)
                .structuredContent(resultOf(text)).build();
    }

    /**
     * 只给正文文本用的结构化输出：与 {@code content} 同一份，别出现「一份有、一份空」——
     * 只认 {@code structuredContent} 的客户端读空的那份就会当成没结果。
     */
    static Map<String, Object> resultOf(String text) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("result", text == null ? "" : text);
        return m;
    }

    static McpSchema.CallToolResult toolError(String message) {
        return McpSchema.CallToolResult.builder().addTextContent(message)
                .structuredContent(resultOf(message)).isError(Boolean.TRUE).build();
    }

    /** 纯 JSON 错误响应（未建立 MCP 会话时的失败，如 token 无效） */
    static ServerResponse jsonError(HttpStatus status, String message) {
        return ServerResponse.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(JSON.toJSONString(Map.of("error", message)));
    }
}
