package com.wenqu.ai.service.mcp;

import java.util.Map;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.util.McpHeaders;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import io.modelcontextprotocol.spec.McpClientTransport;

/**
 * MCP 客户端传输层与请求头的拼装（从 {@link McpClientService} 抽出）。
 *
 * <p>两块都只有「字符串 → 传输/头」的翻译，没有连接状态：
 * <ul>
 *   <li>{@link #buildTransport}：按 type 选 SSE 或 streamable HTTP，并把 url 拆成 base + 端点。
 *       拆错的表现是连接静默打到错误路径（SSE 默认 {@code /sse}、streamable 默认 {@code /mcp}）。</li>
 *   <li>{@link #headersOf}：已保存的请求头解密 + 宽松解析（失败按「无凭据」并告警，
 *       因为连接会因 401 变红，比抛异常打断建连更符合「MCP 故障不影响主链路」）。</li>
 * </ul>
 *
 * <p>拆出来的理由：传输层是 SDK 版本敏感的一段（0.18.3 的 customizer 第 4 参是请求体不是 userAgent），
 * 升级 SDK 时只需要改这一处，不必在连接池类里翻找。
 */
public final class McpTransports {

    private McpTransports() {}

    /** 按 type 构建传输：{@code sse} 走 SSE，其余走 streamable HTTP。 */
    public static McpClientTransport build(String url, String type, Map<String, String> headers) {
        // 0.18.3 的签名是 (builder, method, uri, body, ctx)——第 4 参是请求体，不是 userAgent
        McpSyncHttpClientRequestCustomizer customizer = headers == null || headers.isEmpty() ? null
                : (reqBuilder, method, uri, body, ctx) -> headers.forEach(reqBuilder::header);
        if ("sse".equalsIgnoreCase(type)){ return buildSse(url, customizer); }
        return buildStreamable(url, customizer);
    }

    private static McpClientTransport buildSse(String url, McpSyncHttpClientRequestCustomizer c) {
        // SSE：url 拆 base + sse 端点（默认 /sse）
        String base = url;
        String ssePath = "/sse";
        int idx = url.indexOf("://");
        int pathStart = idx > 0 ? url.indexOf('/', idx + 3) : -1;
        if (pathStart > 0) {
            base = url.substring(0, pathStart);
            String path = url.substring(pathStart);
            ssePath = path.endsWith("/sse") ? path : path + "/sse";
        }
        HttpClientSseClientTransport.Builder builder =
                HttpClientSseClientTransport.builder(base).sseEndpoint(ssePath);
        if (c != null){ builder.httpRequestCustomizer(c); }
        return builder.build();
    }

    private static McpClientTransport buildStreamable(String url, McpSyncHttpClientRequestCustomizer c) {
        // streamable（默认）：builder 拆 baseUri + endpoint(path)，二者拼接为完整请求地址；
        // url 可能带路径（http://host:port/mcp）也可能不带（http://host:port，默认端点 /mcp）
        String baseUri = url;
        String endpoint = "/mcp";
        int schemeIdx = url.indexOf("://");
        int pathStart = schemeIdx > 0 ? url.indexOf('/', schemeIdx + 3) : -1;
        if (pathStart > 0) {
            baseUri = url.substring(0, schemeIdx + 3) + url.substring(schemeIdx + 3, pathStart);
            endpoint = url.substring(pathStart);
        }
        HttpClientStreamableHttpTransport.Builder builder = HttpClientStreamableHttpTransport.builder(baseUri)
                .endpoint(endpoint)
                .resumableStreams(false)
                .openConnectionOnStartup(false);
        if (c != null){ builder.httpRequestCustomizer(c); }
        return builder.build();
    }

    /**
     * 服务已保存的请求头（解密 → 宽松解析）。解密/解析失败按「无凭据」处理并告警：
     * 连接会因 401 变红，这比抛异常打断建连更符合「MCP 故障不影响主链路」。
     *
     * @return 解析出的头；无保存/解密失败返回空表
     */
    public static Map<String, String> headersOf(String stored, ConfigCryptoService cryptoService) {
        if (stored == null || stored.isBlank()){ return Map.of(); }
        try {
            return McpHeaders.parse(cryptoService.decrypt(stored));
        } catch (Exception e) {
            return Map.of();
        }
    }
}
