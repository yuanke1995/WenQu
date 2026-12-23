package com.wenqu.ai.service.document;

import java.net.InetAddress;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;

/**
 * 解析 worker 线程池：创建/热调并发/提交/停机。
 */
@Slf4j
final class ParseWorkerPool {

    /** worker 池：并发即 parse.concurrency，队列只做提交缓冲（队列满走 CallerRuns，绝不丢任务） */
    private volatile ThreadPoolExecutor parseExecutor;

    /** 本实例的任务执行者标识：任务只由抢占它的实例执行（worker 列据此过滤） */
    static String workerId() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            return host + ":" + ProcessHandle.current().pid() + ":" + Long.toHexString(System.nanoTime());
        } catch (Exception e) {
            return "p" + Long.toHexString(System.nanoTime());
        }
    }

    void start(int concurrency, String workerId) {
        parseExecutor = newParseExecutor(concurrency, workerId);
    }

    void submit(Runnable task) {
        parseExecutor.submit(task);
    }

    /** 停机：停止接新任务，等 worker 池里在跑的解析自然收尾 */
    void shutdown() {
        ThreadPoolExecutor ex = parseExecutor;
        if (ex != null) {
            ex.shutdown();
            try {
                if (!ex.awaitTermination(60, TimeUnit.SECONDS)) {
                    log.warn("[PARSE-QUEUE] 解析线程未在 60s 内收尾，强制中断");
                    ex.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                ex.shutdownNow();
            }
        }
    }

    /** 配置热更新：改 parse.concurrency 即时生效（保持既有"保存即生效"习惯） */
    void syncConcurrency(int c) {
        ThreadPoolExecutor ex = parseExecutor;
        if (ex != null && (ex.getCorePoolSize() != c || ex.getMaximumPoolSize() != c)) {
            ex.setCorePoolSize(c);
            ex.setMaximumPoolSize(c);
            log.info("[PARSE-QUEUE] 解析并发调整为 {}", c);
        }
    }

    Integer activeCount() {
        return parseExecutor.getActiveCount();
    }

    Integer queueSize() {
        return parseExecutor.getQueue().size();
    }

    private ThreadPoolExecutor newParseExecutor(int c, String workerId) {
        return ManagedPools.register("doc-parse",
                new ThreadPoolExecutor(c, c, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(1024),
                r -> {
                    Thread t = new Thread(r, "doc-parse-" + workerId);
                    t.setDaemon(false);
                    return t;
                },
                // 兜底绝不丢任务：队列满时让提交方（扫描器）自己慢下来，下一轮再捞
                new ThreadPoolExecutor.CallerRunsPolicy()));
    }
}
