package com.wenqu.ai.service.mcp;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 等待某用户在途连接任务收敛（问答/状态取工具前调用）。
 */
@Slf4j
@Component
class McpConnectionWaiter {

    /**
     * 等待该用户在途的连接任务收敛（问答链路取工具前调用）。
     * initialize 有 30s 硬超时，任务必然结束；上限给 120s 只是防御性封顶（多 server 串行）。
     */
    void awaitConnect(McpUserPool pool, long waitMs) {
        List<Future<?>> pending;
        synchronized (pool) {
            pool.tasks.removeIf(Future::isDone); // 已完成的任务不必再等，也顺带清掉引用
            pending = new ArrayList<>(pool.tasks);
        }
        if (pending.isEmpty()) {
            return;
        }
        long deadline = System.currentTimeMillis() + Math.max(0L, waitMs);
        for (Future<?> t : pending) {
            try {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    log.info("[MCP] 连接等待超过 {}ms，本轮先用已有工具/空集合，后台继续连接", waitMs);
                    return;
                }
                t.get(left, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            } catch (TimeoutException te) {
                log.info("[MCP] 连接等待超过 {}ms，本轮先用已有工具/空集合，后台继续连接", waitMs);
                return;
            } catch (Exception e) {
                log.warn("[MCP] 等待连接任务收敛异常（按当前已连状态继续）: {}", e.getMessage());
            }
        }
    }
}
