package com.wenqu.ai.service.eval;

import java.util.concurrent.ExecutorService;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import com.wenqu.ai.thread.ManagedPools;

/**
 * 检索评估执行线程池（daemon；每组参数/答案评测一个任务，线程局部 override 不污染主线程）。
 *
 * <p>从 {@link RetrievalEvaluationService} 拆出，供检索评估与答案级评测共用。</p>
 */
@Component
class RetrievalEvalPool {

    private final ExecutorService evalPool = ManagedPools.fixed("retrieval-eval", 4, true);

    ExecutorService executor() {
        return evalPool;
    }

    @PreDestroy
    void shutdown() {
        evalPool.shutdownNow();
    }
}
