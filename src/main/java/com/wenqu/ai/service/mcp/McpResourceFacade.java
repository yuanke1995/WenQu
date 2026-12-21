package com.wenqu.ai.service.mcp;

import com.wenqu.ai.common.BizException;
import io.modelcontextprotocol.client.McpSyncClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.service.config.ConfigService;

/**
 * MCP Resources 读取入口。
 */
@Component
@RequiredArgsConstructor
class McpResourceFacade {

    private final McpConnectionCore core;
    private final ConfigService configService;
    private final McpResourceBrowser resourceBrowser;

    /** 列出某用户已连接 server 的资源或资源模板（实现见 {@link McpResourceBrowser#list}）。 */
    public List<Map<String, Object>> listResources(String uid, Set<String> onlyServers, boolean templates) {
        if (uid == null || uid.isBlank()) {
            return List.of();
        }
        McpUserPool pool = core.ensureConnections(uid);
        core.awaitConnect(pool, Math.max(0, configService.getInt("mcp.turnWaitMs", 1500)));
        Map<String, McpSyncClient> snap;
        synchronized (pool) {
            snap = new LinkedHashMap<>(pool.clients);
        }
        return resourceBrowser.list(uid, onlyServers, templates, snap);
    }

    /** 读取一个具体资源（实现见 {@link McpResourceBrowser#read}；blob 只回前 64KB）。 */
    public List<Map<String, Object>> readResource(String uid, String server, String uri) {
        if (uid == null || uid.isBlank()) {
            throw new BizException("需要用户上下文");
        }
        if (server == null || server.isBlank()) {
            throw new BizException("缺少 server 名");
        }
        if (uri == null || uri.isBlank()) {
            throw new BizException("缺少资源 uri");
        }
        McpUserPool pool = core.ensureConnections(uid);
        core.awaitConnect(pool, Math.max(0, configService.getInt("mcp.turnWaitMs", 1500)));
        return resourceBrowser.read(uid, server, uri, () -> {
            synchronized (pool) {
                return pool.clients.get(server);
            }
        });
    }
}
