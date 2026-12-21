package com.wenqu.ai.service.document;

import java.util.concurrent.Semaphore;
import com.wenqu.ai.common.ParseFatalException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 解析队列的配置读取与向量化并发闸（parse.concurrency / taskTimeout / lease / capacity / embedConcurrency）。
 */
final class ParseQueueSettings {

    private final ConfigService configService;

    /** 配置变更时（parse.embedConcurrency）按需增减许可 */
    private final Gate embedGate;
    /** 并发闸的「许可总量」（不是可用量）：热调整时与它比较，避免被在跑任务占用的许可带偏 */
    private volatile int embedPermits;

    ParseQueueSettings(ConfigService configService) {
        this.configService = configService;
        int permits = Math.max(1, embedConcurrency());
        this.embedGate = new Gate(permits);
        this.embedPermits = permits;
    }

    int concurrency() {
        return Math.max(1, configService.getInt("parse.concurrency", 3));
    }

    /** 任务租约时长：应大于任务超时（看门狗先中断，租约只做崩溃兜底） */
    int leaseSeconds() {
        int explicit = configService.getInt("parse.taskLeaseSeconds", 0);
        if (explicit > 0){ return explicit; }
        return (int) (taskTimeoutMillis() / 1000) + 300;
    }

    long taskTimeoutMillis() {
        return Math.max(60_000, configService.getInt("parse.taskTimeoutMs", 30 * 60_000));
    }

    int capacity() {
        return Math.max(50, configService.getInt("parse.queue.capacity", 5000));
    }

    private int embedConcurrency() {
        return Math.max(1, configService.getInt("parse.embedConcurrency", ConfigDefaults.PARSE_EMBED_CONCURRENCY));
    }

    /** 向量化并发闸（parse.embedConcurrency）：多文档并行解析时别把 embedding 服务打爆 */
    void acquireEmbedPermission() {
        syncEmbedGate();
        try {
            embedGate.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ParseFatalException("向量化等待并发名额时被中断");
        }
    }

    void releaseEmbedPermission() {
        embedGate.release();
    }

    /**
     * 并发闸按配置热调整。
     * <p><b>必须按「许可总量」比较，不能按 availablePermits()</b>。
     */
    private synchronized void syncEmbedGate() {
        int want = embedConcurrency();
        if (want > embedPermits) {
            embedGate.release(want - embedPermits);
        } else if (want < embedPermits) {
            // 参数必须为正：reducePermits 不校验语义，只管抛 IllegalArgumentException
            embedGate.reduce(embedPermits - want);
        }
        embedPermits = want;
    }

    /** 并发闸：把 Semaphore 的 protected reducePermits 暴露出来（配置下调并发时需要真的减少许可，不能只增不减） */
    private static final class Gate extends Semaphore {
        Gate(int permits) {
            super(permits);
        }

        void reduce(int reductions) {
            reducePermits(reductions);
        }
    }
}
