package com.wenqu.ai.service.eval;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 检索评估执行线程池（daemon；每组参数/答案评测一个任务，线程局部 override 不污染主线程）。
 *
 * <p>从 {@link RetrievalEvaluationService} 拆出，供检索评估与答案级评测共用。</p>
 */
@Component
class RetrievalEvalPool {

    private final ExecutorService evalPool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "retrieval-eval");
        t.setDaemon(true);
        return t;
    });

    ExecutorService executor() {
        return evalPool;
    }

    @PreDestroy
    void shutdown() {
        evalPool.shutdownNow();
    }
}
