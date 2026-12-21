package com.wenqu.ai.service.mcp;

import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.util.McpHeaders;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import com.wenqu.ai.service.config.ConfigCryptoService;

/**
 * MCP 连接底层：传输层构建、鉴权头解析与配置指纹。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class McpConnectionSupport {

    /** 初始化超时（秒）。SDK（0.18.3）的 initialize 是一个事务：initialize POST +
     * notifications/initialized + postInit 钩子里再串行发一次 tools/list（工具 schema 缓存），
     * 至少两个业务请求串行。外部 server 单请求延迟波动很大（可达 1s~3.5s+），
     * 5s 预算会被两个慢请求叠加击穿 → initialize 整体 TimeoutException
     * （日志表现为 "Client failed to initialize by explicit API call"，cause 是
     * TimeoutException）。30s 与请求超时同量级，慢服务也能完成握手。 */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
    /** 工具调用请求超时（秒） */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);

    private final ConfigCryptoService cryptoService;

    /** 按类型构建传输层并创建同步客户端（未 initialize） */
    McpSyncClient connect(String name, String url, String type, Map<String, String> headers) {
        McpSchema.Implementation clientInfo = new McpSchema.Implementation("wen-qu", "1.0.0");
        McpClient.SyncSpec spec = McpClient.sync(buildTransport(url, type, headers))
                .clientInfo(clientInfo)
                .requestTimeout(REQUEST_TIMEOUT)
                .initializationTimeout(CONNECT_TIMEOUT);
        return spec.build();
    }

    /** streamable（默认）与 sse 两种传输；其余值按 streamable 处理。请求头由 customizer 逐请求注入 */
    private McpClientTransport buildTransport(String url, String type, Map<String, String> headers) {
        return McpTransports.build(url, type, headers);
    }

    /**
     * 服务已保存的请求头（解密 → 宽松解析）。解密/解析失败按「无凭据」处理并告警：
     * 连接会因 401 变红，这比抛异常打断建连更符合「MCP 故障不影响主链路」。
     */
    Map<String, String> headersOf(UserMcp row) {
        String stored = row.getHeaders();
        Map<String, String> headers = McpTransports.headersOf(stored, cryptoService);
        if (!headers.isEmpty() || stored == null || stored.isBlank()) {
            return headers;
        }
        log.warn("[MCP] uid={} server {} 的请求头无法解密或格式非法，本次按无凭据连接",
                row.getUid(), row.getName());
        return headers;
    }

    /** 配置指纹：服务名/地址/类型/启停/请求头任一变化都要重建连接（请求头只比摘要，不把凭据塞进指纹串） */
    String fingerprintOf(java.util.List<UserMcp> rows) {
        StringBuilder sb = new StringBuilder();
        for (UserMcp r : rows) {
            sb.append(r.getName()).append('|').append(r.getUrl()).append('|')
                    .append(r.getType()).append('|').append(r.getEnabled())
                    .append("|h:").append(McpHeaders.digest(r.getHeaders())).append(';');
        }
        return sb.toString();
    }
}
