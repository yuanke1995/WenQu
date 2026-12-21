package com.wenqu.ai.service.mcp;

import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.model.UserMcp;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * MCP 连接定时健康巡检：把「远端挂掉却还显示已连接」的窗口收掉。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class McpPoolPatrol {

    private static final long IDLE_EVICT_MILLIS = 6 * 60 * 60_000L;

    private final McpConnectionCore core;

    /** 上次巡检时刻（固定 5 分钟节流的判据） */
    private volatile long lastPatrolAt = 0;

    /**
     * 定时健康巡检：把「远端挂掉却还显示已连接」的窗口收掉。
     * <p>只碰非空闲池、只碰 connected 服务；远程 listTools 一律在锁外做，失败才在锁内翻红并接上
     * 既有退避重试链。巡检间隔固定 5 分钟。
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 120_000)
    public void patrol() {
        int interval;
        try {
            interval = ConfigDefaults.MCP_PATROL_INTERVAL_MS;
        } catch (Exception e) {
            return;
        }
        if (interval <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (this) {
            if (now - lastPatrolAt < interval) {
                return;
            }
            lastPatrolAt = now;
        }
        for (Map.Entry<String, McpUserPool> e : core.pools().entrySet()) {
            McpUserPool pool = e.getValue();
            if (pool == null || now - pool.lastAccess >= IDLE_EVICT_MILLIS) {
                continue;
            }
            try {
                patrolPool(e.getKey(), pool);
            } catch (Exception ex) {
                log.debug("[MCP] 巡检用户 {} 失败: {}", e.getKey(), ex.toString());
            }
        }
    }

    private void patrolPool(String uid, McpUserPool pool) {
        List<String> names = new ArrayList<>();
        synchronized (pool) {
            for (Map.Entry<String, String> st : pool.states.entrySet()) {
                if ("connected".equals(st.getValue()) && pool.clients.containsKey(st.getKey())) {
                    names.add(st.getKey());
                }
            }
        }
        for (String name : names) {
            McpSyncClient client;
            synchronized (pool) {
                client = pool.clients.get(name);
            }
            if (client == null) {
                continue;
            }
            try {
                List<McpSchema.Tool> tools = client.listTools().tools();
                core.putCacheIfCurrent(pool, name, client, tools);
            } catch (Exception e) {
                handlePatrolFailure(uid, pool, name, client, e);
            }
        }
    }

    private void handlePatrolFailure(String uid, McpUserPool pool, String name,
                                     McpSyncClient client, Exception e) {
        UserMcp row = null;
        int token = 0;
        synchronized (pool) {
            if (pool.clients.get(name) != client) {
                return;
            }
            pool.clients.remove(name);
            pool.states.put(name, "failed:" + McpCodecs.rootMessage(e));
            for (UserMcp r : pool.rows) {
                if (name.equals(r.getName())) {
                    row = r;
                    break;
                }
            }
            Integer t = pool.tokens.get(name);
            token = t == null ? 0 : t;
        }
        log.info("[MCP] uid={} server {} 巡检失败，已翻红并进入退避重试: {}",
                uid, name, McpCodecs.rootMessage(e));
        McpCodecs.closeQuietly(List.of(client));
        if (row != null) {
            core.scheduleRetry(uid, pool, new McpUserPool.ConnectTarget(row, token), 1);
        }
    }
}
