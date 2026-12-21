package com.wenqu.ai.service.mcp;

import com.wenqu.ai.model.ApiKey;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.Map;

/**
 * 平台级 MCP 入口 /ai/mcp 请求处理（从 {@link McpServerService} 抽出）。
 * <p>
 * 平台级入口：一个地址暴露整套能力，凭据是请求头里的 API Key，身份 = Key 的创建者。
 * <p>
 * 与 per-agent 端点的分工：端点不属于某个智能体，工具集固定（无状态传输下 tools 在注册时就固定，
 * 不能按凭据动态变化），因此<b>权限在每个 handler 内按身份裁决</b>——可见的知识库、可用的智能体
 * 与这个人在网页上看到的完全一致（复用 ResourceVisibilityService 与 AgentService 的既有口径）。
 */
@Slf4j
final class McpPlatformEndpointHandler {

    private McpPlatformEndpointHandler() {
    }

    static ServerResponse handle(McpServerService service, ServerRequest request) throws Exception {
        if (!service.enabled()) {
            return McpRequestSupport.jsonError(HttpStatus.NOT_FOUND, "MCP 端点未启用（可在系统设置开启）");
        }
        String plainKey = McpRequestSupport.credential(request);
        ApiKey key = plainKey.isEmpty() ? null : service.apiKeyService().verify(plainKey);
        if (key == null || key.getMcpEnabled() == null || key.getMcpEnabled() != 1) {
            log.warn("[MCP-SERVER] 平台级入口凭据无效或未授权 ip={}", McpRequestSupport.clientIp(request));
            return McpRequestSupport.jsonError(HttpStatus.UNAUTHORIZED,
                    "API Key 无效，或未授权访问 MCP 入口（需在「API 密钥」中开启）");
        }
        WebMvcStatelessServerTransport transport = buildTransport(service, key);
        McpServer.sync(transport)
                .serverInfo(new McpSchema.Implementation("wenqu", "1.0.0"))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .instructions("问渠（WenQu）知识中枢：可检索调用者可见的知识库、向智能体提问、"
                        + "列出可见的知识库与可用智能体。所有能力都按调用者自身的可见范围执行。")
                .tools(McpPlatformTools.platformTools(service))
                .build();
        service.apiKeyService().touchLastUsed(key.getId());
        return transport.getRouterFunction().route(request)
                .orElseThrow(() -> new IllegalStateException("MCP 传输层路由未命中（平台级入口）"))
                .handle(request);
    }

    private static WebMvcStatelessServerTransport buildTransport(McpServerService service, ApiKey key) {
        return WebMvcStatelessServerTransport.builder()
                .messageEndpoint(McpServerService.PLATFORM_ENDPOINT)
                .contextExtractor(req -> McpTransportContext.create(Map.of(
                        McpRequestSupport.CTX_API_KEY, key,
                        McpRequestSupport.CTX_IP, McpRequestSupport.clientIp(req))))
                .securityValidator(headers -> McpRequestSupport.validateHeaders(
                        service.configService(), headers))
                .build();
    }
}
