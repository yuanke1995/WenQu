package com.wenqu.ai.service.eval;

import java.util.concurrent.ExecutorService;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.thread.ManagedPools;

/**
 * 检索评估执行线程池（daemon；每组参数/答案评测一个任务，线程局部 override 不污染主线程）。
 *
 * <p>从 {@link RetrievalEvaluationService} 拆出，供检索评估与答案级评测共用。</p>
 */
@Component
class RetrievalEvalPool {

    private final ExecutorService evalPool = ManagedPools.fixed("retrieval-eval", 4, true);
    private final TaskEventHub eventHub;

    RetrievalEvalPool(TaskEventHub eventHub) {
        this.eventHub = eventHub;
    }

    /** 答案级评测状态事件（由线程池协作者转发，避免业务服务直接多挂一个推送依赖）。 */
    void publishAnswer(String runId, boolean running, int done, int total) {
        eventHub.publishEvalAnswer(runId, running, done, total);
    }

    ExecutorService executor() {
        return evalPool;
    }

    @PreDestroy
    void shutdown() {
        evalPool.shutdownNow();
    }
}
