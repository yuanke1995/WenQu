package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.vo.mcp.McpInvokeVo;
import com.wenqu.ai.vo.mcp.McpProbeVo;
import com.wenqu.ai.vo.mcp.McpToolSchemaVo;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * MCP 工具探测、schema 查询与试调用。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class McpToolInvoker {

    private final McpConnectionCore core;
    private final McpConnectionSupport support;
    private final McpToolCallbackSupplier callbackSupplier;
    private final ConfigService configService;
    private final McpToolLabelService labelService;
    private final McpProbeService probeService;

    /**
     * 临时连接测试（"添加服务"弹窗里用）：**不落配置、不进该用户的连接池**，连上取工具清单即关闭。
     * 用于"先测再存"，避免填错地址还得先保存再回来删。
     *
     * @param headersJson 本次显式填写的请求头（明文 JSON，已由 Controller 校验）；为空时若给了
     *                    {@code serverId} 则取该服务已保存的凭据——编辑态回显只有键名、拿不到明文，
     *                    不这样「测试连接」会对已存凭据的服务必然失败
     */
    public McpProbeVo probe(String url, String type, String headersJson, boolean headersExplicit,
                            String uid, String serverId) {
        return probeService.probe(url, type, headersJson, headersExplicit, uid, serverId,
                (targetUrl, headers) -> support.connect("probe", targetUrl, type, headers));
    }

    /**
     * 单个工具的入参 schema（管理页「试调用」右侧参数说明用）。
     * <p>优先读连接池里的工具缓存；缓存没有时对该服务发一次 listTools（只在用户打开弹窗时发生）。
     * 服务未连接/工具不存在都走 {@link BizException}：管理页已经拿到工具清单，这里失败说明
     * 连接在打开弹窗的间隙掉了，直接告诉用户比返回一份空 schema 更可预期。
     */
    public McpToolSchemaVo toolSchema(String uid, String serverName, String toolName) {
        McpUserPool pool = core.ensureConnections(uid);
        core.awaitConnect(pool, Math.max(0, configService.getInt("mcp.turnWaitMs", 1500)));
        McpSyncClient client;
        List<McpSchema.Tool> cachedTools = null;
        synchronized (pool) {
            client = pool.clients.get(serverName);
            var cached = pool.toolsCache.get(serverName);
            if (cached != null) {
                cachedTools = cached.tools();
            }
        }
        if (client == null) {
            throw new BizException("服务「" + serverName + "」当前未连接，拿不到入参说明");
        }
        List<McpSchema.Tool> tools = cachedTools;
        if (tools == null) {
            try {
                tools = client.listTools().tools();
                core.putCacheIfCurrent(pool, serverName, client, tools);
            } catch (Exception e) {
                throw new BizException("获取工具清单失败：" + McpCodecs.rootMessage(e));
            }
        }
        McpSchema.Tool target = tools.stream()
                .filter(t -> toolName.equals(t.name()))
                .findFirst().orElse(null);
        if (target == null) {
            throw new BizException("找不到工具「" + toolName + "」");
        }
        Map<String, Object> schema = schemaOf(target.inputSchema());
        return new McpToolSchemaVo(
                target.name(),
                Objects.requireNonNullElse(labelService.label(uid, target.name()), target.name()),
                target.description() == null ? "" : target.description(),
                schema);
    }

    private Map<String, Object> schemaOf(McpSchema.JsonSchema js) {
        Map<String, Object> schema = new LinkedHashMap<>();
        if (js == null) {
            schema.put("type", "object");
            schema.put("properties", Map.of());
            return schema;
        }
        schema.put("type", js.type() == null ? "object" : js.type());
        schema.put("properties", js.properties() == null ? Map.of() : js.properties());
        putIfNotNull(schema, "required", js.required());
        putIfNotNull(schema, "additionalProperties", js.additionalProperties());
        putIfNotNull(schema, "$defs", js.defs());
        putIfNotNull(schema, "definitions", js.definitions());
        return schema;
    }

    private static void putIfNotNull(Map<String, Object> schema, String key, Object value) {
        if (value != null) {
            schema.put(key, value);
        }
    }

    /**
     * 管理页「试调用」：真实执行一次工具调用。
     * <p>复用 {@link #toolCallbacks} 取回调（审计包装随之生效，channel=outbound、agentId 为空）；
     * 工具按<b>裸名</b>匹配（Spring AI 的 callback 名带 {@code w_q_} 前缀，见 WorkflowEngine 的同款判据）。
     * <p>业务失败（工具报错/超时/找不到工具）返回 {@code ok=false} 而不是抛 5xx：试调用本来就是
     * 「看看它会怎么坏」的入口，前端要把错误原文展示出来。返回正文截 50KB，避免一次大结果撑爆响应。
     */
    public McpInvokeVo invokeTool(String uid, String serverName, String toolName,
                                  Map<String, Object> args) {
        return invokeTool(uid, serverName, toolName, args, false);
    }

    /**
     * 浏览器能力内部直调：绕过「平台浏览器不进模型工具表」的过滤。
     * 仅供 {@link com.wenqu.ai.service.BrowserTools} 使用（云执行位置）。
     */
    public String callBrowserTool(String uid, String toolName, Map<String, Object> args) {
        McpInvokeVo r = invokeTool(uid, BrowserTools.PLATFORM_BROWSER_SERVER, toolName, args, true);
        if (r == null) {
            return "云端浏览器调用失败：无返回结果";
        }
        if (r.ok()) {
            return r.resultText() == null ? "" : r.resultText();
        }
        return "云端浏览器调用失败：" + (r.error() == null ? "" : r.error());
    }

    private McpInvokeVo invokeTool(String uid, String serverName, String toolName,
                                   Map<String, Object> args, boolean internalBrowser) {
        long start = System.currentTimeMillis();
        List<ToolCallback> callbacks = callbackSupplier.toolCallbacks(uid, Set.of(serverName), null,
                internalBrowser);
        ToolCallback target = callbacks.stream()
                .filter(c -> toolName.equals(McpCodecs.originalToolName(c)))
                .findFirst().orElse(null);
        if (target == null) {
            return McpCodecs.invokeFail("找不到工具「" + toolName +
                    "」（服务未启用、连接失败或该服务没有同名工具）", start);
        }
        try {
            String text = target.call(JSON.toJSONString(args == null ? Map.of() : args));
            String body = text == null ? "" : text;
            return new McpInvokeVo(true,
                    body.length() > 50_000 ? body.substring(0, 50_000) + "…" : body,
                    null, System.currentTimeMillis() - start);
        } catch (Exception e) {
            return McpCodecs.invokeFail(e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage(), start);
        }
    }
}
