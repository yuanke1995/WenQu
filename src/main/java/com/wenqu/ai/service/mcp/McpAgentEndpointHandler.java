package com.wenqu.ai.service.mcp;

import com.wenqu.ai.common.BizException;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.Map;

/**
 * per-agent MCP 端点请求处理（从 {@link McpServerService} 抽出）。
 */
@Slf4j
final class McpAgentEndpointHandler {

    private McpAgentEndpointHandler() {
    }

    /**
     * 处理一次 Streamable HTTP 请求：解析 token → 构建该智能体的无状态 MCP Server → 交给传输层处理。
     * <p>
     * token 无效/未开启/已停用一律 404（不泄露存在性，与游客分享同口径）。
     */
    static ServerResponse handle(McpServerService service, ServerRequest request) throws Exception {
        String token = request.pathVariable("token");
        if (!service.enabled()) {
            return McpRequestSupport.jsonError(HttpStatus.NOT_FOUND, "MCP 端点未启用（可在系统设置开启）");
        }
        McpAgentEndpoint.Resolved resolved;
        try {
            resolved = McpAgentEndpoint.resolve(service, token);
        } catch (BizException e) {
            log.warn("[MCP-SERVER] 端点解析失败 token={}***: {}",
                    McpRequestSupport.tokenPrefix(token), e.getMessage());
            return McpRequestSupport.jsonError(HttpStatus.NOT_FOUND, e.getMessage());
        }
        WebMvcStatelessServerTransport transport = buildTransport(service, token);
        McpServer.sync(transport)
                .serverInfo(new McpSchema.Implementation("wenqu", "1.0.0"))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .instructions("问渠智能体「" + McpAgentEndpoint.agentName(resolved.agent()) + "」的 MCP 端点。"
                        + "调用唯一工具即可向该智能体提问，它会检索自己的知识库并给出完整回答。")
                .tools(new McpStatelessServerFeatures.SyncToolSpecification(
                        McpAgentEndpoint.buildTool(resolved.agent()),
                        (ctx, call) -> McpAgentAsk.ask(service, resolved, ctx, call)))
                .build();
        // 传输层自己的 RouterFunction 绑定的是本 token 的具体路径，这里把请求交给它处理
        return transport.getRouterFunction().route(request)
                .orElseThrow(() -> new IllegalStateException(
                        "MCP 传输层路由未命中: " + McpRequestSupport.tokenPrefix(token)))
                .handle(request);
    }

    private static WebMvcStatelessServerTransport buildTransport(McpServerService service, String token) {
        return WebMvcStatelessServerTransport.builder()
                .messageEndpoint(McpServerService.ENDPOINT_PREFIX + token)
                .contextExtractor(req -> McpTransportContext.create(Map.of(
                        McpRequestSupport.CTX_TOKEN, token,
                        McpRequestSupport.CTX_IP, McpRequestSupport.clientIp(req))))
                // MCP 规范要求 HTTP 传输校验 Origin（防 DNS rebinding 攻击）
                .securityValidator(headers -> McpRequestSupport.validateHeaders(
                        service.configService(), headers))
                .build();
    }
}
