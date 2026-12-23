package com.wenqu.ai.service.workflow;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;

/**
 * 工作流异步运行的派发池（从 {@link WorkflowService} 抽出）。
 *
 * <p>为什么单独一个池、且与 run 级超时池分开：异步任务若与超时包装同池，池满时「等超时的任务」
 * 和「排队的任务」互相等待，直接死锁。
 *
 * <p>两个旋钮都在<b>运行时</b>现读，因为它们的语义不同：
 * <ul>
 *   <li>{@code workflow.maxConcurrentRuns}：线程数，改完热调（调大先改上限、调小先改核心，
 *       否则 core &gt; max 会被 {@link ThreadPoolExecutor} 拒绝）；</li>
 *   <li>{@code workflow.runQueueCapacity}：队列容量，{@link LinkedBlockingQueue} 的容量是构造期常量，
 *       于是在<b>入队前</b>比对现值——调小只拦后续任务，不动已排队的 run。</li>
 * </ul>
 *
 * <p>队列满即拒绝（fail-loud），不无限堆积。
 */
@Slf4j
final class WorkflowDispatchPool {

    /** 宿主出口：并发上限/队列容量的当前值。 */
    interface Host {
        int maxConcurrentRuns();

        int runQueueCapacity();

        /** 并发上限变化时回调（WorkflowService 挂配置监听）。 */
        void onConcurrencyChanged(int want, int have);
    }

    private volatile ThreadPoolExecutor pool;

    /** 派发池（懒建；core=max=并发上限，有界队列=排队容量，满则拒绝） */
    ThreadPoolExecutor pool(Host host) {
        ThreadPoolExecutor p = pool;
        if (p != null){ return p; }
        synchronized (this) {
            if (pool == null) {
                int concurrency = Math.max(1, host.maxConcurrentRuns());
                pool = ManagedPools.register("wf-async", new ThreadPoolExecutor(concurrency, concurrency,
                        60L, TimeUnit.SECONDS,
                        new CapacityQueue(host),
                        r -> {
                            Thread t = new Thread(r, "wf-async");
                            t.setDaemon(true);
                            return t;
                        }));
            }
            return pool;
        }
    }

    /** 热调并发上限：池还没被首次使用时不建（保持懒建语义，下次用到自然按新值建）。 */
    void applyConcurrency(Host host, int want) {
        ThreadPoolExecutor p = pool;
        if (p == null){ return; }
        int have = p.getCorePoolSize();
        if (want == have){ return; }
        // 调大先改上限、调小先改核心，否则 core>max 会被 ThreadPoolExecutor 拒绝
        if (want > have) {
            p.setMaximumPoolSize(want);
            p.setCorePoolSize(want);
        } else {
            p.setCorePoolSize(want);
            p.setMaximumPoolSize(want);
        }
        log.info("[workflow] 异步运行并发上限已热调为 {}（原 {}，workflow.maxConcurrentRuns）", want, have);
        host.onConcurrencyChanged(want, have);
    }

    /**
     * 排队容量现读配置：{@link LinkedBlockingQueue} 的容量是构造期常量，这里在入队前比对现值，
     * 于是 {@code workflow.runQueueCapacity} 改完即生效（调小只拦后续任务，不动已排队的 run）。
     */
    private static final class CapacityQueue extends LinkedBlockingQueue<Runnable> {
        private final Host host;

        CapacityQueue(Host host) {
            this.host = host;
        }

        @Override
        public boolean offer(Runnable r) {
            return size() < Math.max(1, host.runQueueCapacity()) && super.offer(r);
        }
    }

    /** 队列容量默认值（配置缺省时用，与 ConfigDefaults 同源）。 */
    static int defaultCapacity() {
        return ConfigDefaults.WORKFLOW_RUN_QUEUE_CAPACITY;
    }
}
