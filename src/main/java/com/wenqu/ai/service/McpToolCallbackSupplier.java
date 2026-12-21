package com.wenqu.ai.service;

import com.wenqu.ai.mapper.McpCallLogMapper;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按用户当前连接池装配 MCP 工具回调（含审计包装与缓存刷新）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class McpToolCallbackSupplier {

    private final McpConnectionCore core;
    private final ConfigService configService;
    private final McpCallLogMapper mcpCallLogMapper;

    /** internalBrowser=true 时允许「浏览器操作」平台服务进入回调表（BrowserTools 云执行位置直调用）。 */
    List<ToolCallback> toolCallbacks(String uid, Set<String> onlyServers, String agentId,
                                     boolean internalBrowser) {
        if (onlyServers != null && onlyServers.isEmpty()) {
            return List.of(); // 智能体显式"不使用任何 MCP"：连接都不必建立
        }
        if (uid == null || uid.isBlank()) {
            return List.of();
        }
        McpUserPool pool = core.ensureConnections(uid);
        // 连接是后台任务。问答链路只等一个有界窗口：连接没收敛就用已有连接/缓存工具先答，
        // 后台继续连，下一轮自然拿到新工具。若无限等待，一个不可达的 MCP 服务
        // 能把新会话的首轮拖到超时。
        core.awaitConnect(pool, Math.max(0, configService.getInt("mcp.turnWaitMs", 1500)));

        // 锁内只做快照，listTools 在锁外发：问答链路对每个 server 的 listTools（远端挂起可吃满
        // 60s 请求超时）若持着池锁，会把 /status 这类只读本地快照的消费方一起堵在锁上
        // （智能体列表转圈的同一根因）。临界区纪律见 {@link McpUserPool}。
        Map<String, McpSyncClient> snap;
        Map<String, McpUserPool.CachedTools> cacheSnap;
        synchronized (pool) {
            snap = new LinkedHashMap<>(pool.clients);
            cacheSnap = new LinkedHashMap<>(pool.toolsCache);
        }
        List<ToolCallback> callbacks = new ArrayList<>();
        Map<String, String> failed = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        // 平台「浏览器操作」的工具已被 BROWSER 族（BrowserProvider/BrowserTools）统一接管：
        // 模型侧只挂那一套 browser_*，这里无论是否点名都不得把同一批工具直接挂进 MCP 工具表，
        // 否则同名工具在模型工具表里出现两次，说明与审批属性都不可控。
        // BrowserTools 走 invokeTool(uid, "浏览器操作", ...) 直调，不受本过滤影响。
        for (Map.Entry<String, McpSyncClient> entry : snap.entrySet()) {
            if (onlyServers != null && !onlyServers.contains(entry.getKey())) {
                continue;
            }
            if (!internalBrowser && BrowserTools.PLATFORM_BROWSER_SERVER.equals(entry.getKey())) {
                continue;
            }
            processEntry(pool, uid, entry.getKey(), entry.getValue(), cacheSnap.get(entry.getKey()),
                    now, agentId, callbacks, failed);
        }
        // 失败状态回写锁内做，且仅当池里仍是快照到的那个连接——期间配置重建换了新 client 就不覆盖
        if (!failed.isEmpty()) {
            synchronized (pool) {
                failed.forEach((name, st) -> {
                    if (pool.clients.get(name) == snap.get(name)) {
                        pool.states.put(name, st);
                    }
                });
            }
        }
        return callbacks;
    }

    private void processEntry(McpUserPool pool, String uid, String serverName, McpSyncClient client,
                              McpUserPool.CachedTools cached, long now, String agentId,
                              List<ToolCallback> callbacks, Map<String, String> failed) {
        if (cached != null && cached.fresh(now)) {
            addCallbacks(callbacks, client, cached.tools(), uid, serverName, agentId);
            return;
        }
        if (cached != null) {
            // 过期：旧清单先照常返回（问答不被远程列表拖住），后台单飞刷新，下一轮拿新的
            addCallbacks(callbacks, client, cached.tools(), uid, serverName, agentId);
            core.refreshToolsAsync(pool, uid, serverName, client);
            return;
        }
        try {
            List<McpSchema.Tool> tools = client.listTools().tools();
            addCallbacks(callbacks, client, tools, uid, serverName, agentId);
            core.putCacheIfCurrent(pool, serverName, client, tools);
        } catch (Exception e) {
            log.warn("[MCP] uid={} 拉取 server {} 工具列表失败（跳过该 server）: {}",
                    uid, serverName, e.getMessage());
            failed.put(serverName, "failed:" + e.getMessage());
        }
    }

    private void addCallbacks(List<ToolCallback> callbacks, McpSyncClient client,
                              List<McpSchema.Tool> tools, String uid, String serverName, String agentId) {
        for (McpSchema.Tool tool : tools) {
            callbacks.add(auditCallback(client, tool, uid, serverName, agentId));
        }
    }

    /** 回调统一走审计包装（SyncMcpToolCallback 子类：保留裸名，工作流按裸名找工具不受影响） */
    private ToolCallback auditCallback(McpSyncClient client, McpSchema.Tool tool, String uid, String server,
                                       String agentId) {
        return new McpOutboundAuditCallback(client, tool, mcpCallLogMapper, uid, server, agentId);
    }
}
