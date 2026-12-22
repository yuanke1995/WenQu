package com.wenqu.ai.executor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import lombok.extern.slf4j.Slf4j;

/**
 * 虚拟执行器（SSH 远端主机）的装配、缓存与独立线程调用。
 *
 * <p>从 {@link ExecutorRegistry} 抽出：虚拟执行器不走 Redis 队列，
 * 只涉及本地映射、装配口与线程池，和共享队列通道相互独立。
 */
@Slf4j
final class VirtualExecutorInvoker {

    /** 本进程已装配的虚拟执行器（ssh:&lt;hostId&gt;）。 */
    private final Map<String, ExecutorRegistry.VirtualExecutor> virtuals = new ConcurrentHashMap<>();
    /** 虚拟执行器的按需装配口（SSH 主机服务）；没有 SSH 能力时保持 null，行为与原来一致。 */
    private volatile ExecutorRegistry.VirtualExecutorProvider virtualProvider;
    /** 虚拟执行器调用线程池：SSH 网络 IO 不能占住调用方线程，超时由 future 控制。 */
    private final ExecutorService virtualPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "executor-virtual");
        t.setDaemon(true);
        return t;
    });

    void setProvider(ExecutorRegistry.VirtualExecutorProvider provider) {
        this.virtualProvider = provider;
    }

    /** 取/按需装配虚拟执行器；非虚拟 id 返回 null（走原来的 Redis 设备通道）。 */
    ExecutorRegistry.VirtualExecutor lookup(String virtualId) {
        if (virtualId == null || virtualId.isBlank()){ return null; }
        ExecutorRegistry.VirtualExecutor v = virtuals.get(virtualId);
        if (v != null){ return v; }
        ExecutorRegistry.VirtualExecutorProvider p = virtualProvider;
        if (p == null){ return null; }
        v = p.resolve(virtualId);
        if (v != null){ virtuals.put(virtualId, v); }
        return v;
    }

    /** 主机被改/删时清缓存（下一次调用重新装配）。 */
    void invalidate(String virtualId) {
        if (virtualId == null){ return; }
        ExecutorRegistry.VirtualExecutor v = virtuals.remove(virtualId);
        if (v != null) {
            try {
                v.close();
            } catch (Exception e) {
                log.warn("[EXECUTOR] 关闭虚拟执行器失败 {}: {}", virtualId, e.getMessage());
            }
        }
    }

    void shutdown() {
        virtualPool.shutdownNow();
    }

    /**
     * 在独立线程里执行一次虚拟执行器调用并等待结果。
     * 虚拟执行器跑在独立线程：把租户/身份随调用带过去，审计与凭据隔离不依赖 ThreadLocal 是否被重放。
     */
    ExecutorRegistry.Result invoke(String executorId, ExecutorRegistry.VirtualExecutor virtual,
                                   String op, Map<String, Object> args, long timeoutMs) {
        try {
            Map<String, Object> vargs = args == null ? new LinkedHashMap<>() : new LinkedHashMap<>(args);
            String tenant = TenantContext.current();
            if (tenant != null && !tenant.isBlank()){ vargs.putIfAbsent("_tenantId", tenant); }
            String uid = RequestUser.uid();
            if (uid != null && !uid.isBlank()){ vargs.putIfAbsent("_uid", uid); }
            Future<ExecutorRegistry.Result> f = virtualPool.submit(() -> virtual.execute(op, vargs));
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return ExecutorRegistry.Result.fail("E_TIMEOUT", "SSH 远端执行超时（" + op + "）");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ExecutorRegistry.Result.fail("E_IO", "SSH 调用被中断");
        } catch (Exception e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            if (c instanceof IllegalArgumentException iae) {
                return ExecutorRegistry.Result.fail("E_INVALID", iae.getMessage());
            }
            log.warn("[EXECUTOR] 虚拟执行器调用失败 op={} executor={}: {}", op, executorId, c.getMessage());
            return ExecutorRegistry.Result.fail("E_IO", "远端执行异常：" + c.getMessage());
        }
    }
}
