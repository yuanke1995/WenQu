package com.wenqu.ai.thread;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;

/**
 * 受管线程池工厂：统一命名、登记与停机。
 * <p>各业务自建池仍保留舱壁隔离（不共用队列/线程），但创建出口收口到这里，
 * 线程名统一带前缀与序号，停机由 {@link ThreadPoolLifecycle} 统一 shutdownNow；
 * 新增池不得再直接 {@code Executors.new*}。
 */
@Slf4j
public final class ManagedPools {

    private static final List<Entry> POOLS = new CopyOnWriteArrayList<>();

    private record Entry(String name, ExecutorService pool) {
    }

    private ManagedPools() {
    }

    public static ScheduledExecutorService singleScheduled(String name, boolean daemon) {
        return register(name, Executors.newSingleThreadScheduledExecutor(factory(name, daemon)));
    }

    public static ScheduledExecutorService scheduled(String name, int threads, boolean daemon) {
        return register(name, Executors.newScheduledThreadPool(threads, factory(name, daemon)));
    }

    public static ExecutorService fixed(String name, int threads, boolean daemon) {
        return register(name, Executors.newFixedThreadPool(threads, factory(name, daemon)));
    }

    public static ExecutorService single(String name, boolean daemon) {
        return register(name, Executors.newSingleThreadExecutor(factory(name, daemon)));
    }

    public static ExecutorService cached(String name, boolean daemon) {
        return register(name, Executors.newCachedThreadPool(factory(name, daemon)));
    }

    public static <T extends ExecutorService> T register(String name, T pool) {
        POOLS.add(new Entry(name, pool));
        log.debug("[POOL] 登记线程池 {}（当前共 {} 个）", name, POOLS.size());
        return pool;
    }

    private static ThreadFactory factory(String name, boolean daemon) {
        AtomicInteger seq = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, name + "-" + seq.getAndIncrement());
            t.setDaemon(daemon);
            return t;
        };
    }

    /** 运维可见性：当前登记的所有线程池排队/活跃情况。 */
    public static String describe() {
        StringBuilder sb = new StringBuilder();
        for (Entry e : POOLS) {
            if (e.pool() instanceof java.util.concurrent.ThreadPoolExecutor t) {
                if (sb.length() > 0) { sb.append(", "); }
                sb.append(e.name()).append("(active=").append(t.getActiveCount())
                        .append(",queue=").append(t.getQueue().size())
                        .append(",pool=").append(t.getPoolSize()).append(")");
            }
        }
        return sb.toString();
    }

    /** 容器停机统一收口：中断全部登记池。 */
    public static void shutdownAll() {
        for (Entry e : POOLS) {
            try {
                e.pool().shutdownNow();
            } catch (Exception ex) {
                log.warn("[POOL] 停止线程池 {} 异常: {}", e.name(), ex.getMessage());
            }
        }
        POOLS.clear();
    }
}
