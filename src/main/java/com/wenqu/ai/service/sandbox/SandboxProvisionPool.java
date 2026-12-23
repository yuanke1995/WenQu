package com.wenqu.ai.service.sandbox;

import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.sandbox.ProvisionerSandboxProvider;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.thread.ManagedPools;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import lombok.extern.slf4j.Slf4j;

/**
 * 沙盒装配线程池：聊天开轮有界等待与热池预热。
 */
@Slf4j
class SandboxProvisionPool {

    /**
     * 聊天开轮时等沙盒装配的上限。超了就<b>本轮先不挂沙盒</b>，装配继续在后台跑完并进缓存，
     * 下一轮直接命中——问答本身的路由/检索/模型调用不等它。
     * <p>为什么必须有这道闸：装配要建沙盒容器（正常 3 秒，provisioner 侧健康检查最长 300 秒），
     * 而这一步在框架建实例之前，卡住时整轮一个字节都出不来。
     * <p>取 10 秒：正常创建 + 健康检查耗时远小于此；真赶上基础设施慢，本轮先不挂沙盒，
     * 比让用户对着空屏等强。
     */
    private static final long ATTACH_TIMEOUT_MS = 10_000;

    private final ConfigService configService;
    private final ProvisionerSandboxProvider provider;
    private final SandboxContextFactory contextFactory;

    /**
     * 沙盒装配线程池：固定 2 个 daemon 线程、有界队列。队列满时直接拒（AbortPolicy → 调用侧
     * 当场返回 null），<b>绝不回落到调用线程同步等</b>——那正是要避免的卡顿。
     * 线程里跑的是 HTTP create，超时后不取消任务：让它把容器建完、进 provider 缓存，下一轮可用。
     */
    private final ThreadPoolExecutor attachPool = ManagedPools.register("sandbox-attach", new ThreadPoolExecutor(
            2, 2, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8),
            r -> {
                Thread t = new Thread(r, "sandbox-attach");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy()));

    /**
     * 热池预热的后台装配池：独立单线程 + 有界队列 + 全局在飞上限，
     * 不占问答 attachPool。
     */
    private final ThreadPoolExecutor provisionPool = ManagedPools.register("sandbox-provision", new ThreadPoolExecutor(
            1, 1, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4),
            r -> {
                Thread t = new Thread(r, "sandbox-provision");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy()));
    private final AtomicInteger provisionInFlight = new AtomicInteger();
    private final Set<String> provisioning = ConcurrentHashMap.newKeySet();

    SandboxProvisionPool(ConfigService configService, ProvisionerSandboxProvider provider,
                         SandboxContextFactory contextFactory) {
        this.configService = configService;
        this.provider = provider;
        this.contextFactory = contextFactory;
    }

    SandboxContext frameworkSandboxContext(String sessionId, String uid, boolean unrestrictedWrites) {
        return contextFactory.frameworkSandboxContext(sessionId, uid, unrestrictedWrites);
    }

    /**
     * 热池预热：把该用户的用户级沙盒提前建好。
     *
     * <p>必须 {@code sandbox.userScope=true}——作用域是 uid，之后同一用户任意无工作区会话都会命中
     * 这个容器；否则预建出来的是会话级容器，没人能复用，纯浪费。伪会话语义（{@code pool:<uid>}）
     * 只用来占位日志/进程标记，不会落到会话表。
     */
    void prewarmUser(String uid) {
        if (!configService.getBoolean("sandbox.userScope", false)) {
            return;
        }
        if (uid == null || uid.isBlank()) {
            return;
        }
        submitProvision("pool:" + uid, uid, "热池预热");
    }

    /** 热池预热的后台装配：单线程有界队列 + 全局在飞上限，去重键为 会话|用户。 */
    private void submitProvision(String sessionId, String uid, String label) {
        if (sessionId == null || sessionId.isBlank() || uid == null || uid.isBlank()) {
            return;
        }
        String key = sessionId + "|" + uid;
        if (!provisioning.add(key)) {
            return;
        }
        int max = Math.max(1, ConfigDefaults.CHAT_ASYNC_WORKSPACE_MAX);
        if (provisionInFlight.incrementAndGet() > max) {
            provisionInFlight.decrementAndGet();
            provisioning.remove(key);
            return;
        }
        try {
            provisionPool.execute(() -> {
                long beganAt = System.currentTimeMillis();
                try {
                    SandboxContext ctx = contextFactory.frameworkSandboxContext(sessionId, uid, false);
                    if (ctx != null) {
                        log.info("[SANDBOX] {}装配完成 session={} 用时={}ms",
                                label, sessionId, System.currentTimeMillis() - beganAt);
                    } else {
                        log.warn("[SANDBOX] {}未完成（下一轮仍可重试） session={}", label, sessionId);
                    }
                } catch (Exception e) {
                    log.warn("[SANDBOX] {}装配失败（下一轮仍可重试） session={}: {}",
                            label, sessionId, e.toString());
                } finally {
                    provisionInFlight.decrementAndGet();
                    provisioning.remove(key);
                }
            });
        } catch (RejectedExecutionException e) {
            provisionInFlight.decrementAndGet();
            provisioning.remove(key);
            log.info("[SANDBOX] {}队列已满，跳过本次装配 session={}", label, sessionId);
        }
    }

    /**
     * {@link #frameworkSandboxContext} 的有界版：聊天开轮只等 {@link #ATTACH_TIMEOUT_MS}。
     *
     * <p>超时不取消任务——装配线程继续把容器建出来并进 provider 缓存，下一轮命中即成。
     * 这样「基础设施慢/卡」的代价只落在第一轮少几个文件工具上，而不是把整条问答按在那里。
     */
    SandboxContext frameworkSandboxContextBounded(String sessionId, String uid, boolean unrestrictedWrites) {
        if (sessionId == null || sessionId.isBlank() || uid == null || uid.isBlank()) {
            return null;
        }
        Future<SandboxContext> future;
        try {
            future = attachPool.submit(() ->
                    contextFactory.frameworkSandboxContext(sessionId, uid, unrestrictedWrites));
        } catch (RejectedExecutionException e) {
            log.warn("[SANDBOX] 沙盒装配队列已满，本轮不挂沙盒: session={}", sessionId);
            return null;
        }
        try {
            return future.get(ATTACH_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // 打标：后台那次 create 还在飞，本轮其余沙盒取用（工具调用/框架 build）直接失败，
            // 不要再去抢它持有的 scope 锁；create 返回时标记自动摘掉。
            provider.markAssemblyPending(sessionId, uid);
            log.warn("[SANDBOX] 沙盒装配超过 {}ms，本轮先不挂沙盒（装配继续在后台，下一轮可用）: session={}",
                    ATTACH_TIMEOUT_MS, sessionId);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException e) {
            log.warn("[SANDBOX] 沙盒装配失败，本轮不挂沙盒: session={} {}", sessionId, e.getCause());
            return null;
        }
    }

    /** 停服务时把还在跑的装配线程放掉（daemon 不拦退出，这里只是让热重启/测试干净）。 */
    void shutdownAttachPool() {
        attachPool.shutdownNow();
        provisionPool.shutdownNow();
    }
}
