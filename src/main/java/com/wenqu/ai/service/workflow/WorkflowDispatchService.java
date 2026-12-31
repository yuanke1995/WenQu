package com.wenqu.ai.service.workflow;

import java.time.LocalDateTime;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 异步运行派发（从 {@link WorkflowService} 抽出）：
 * 投递异步运行、排队占位、队列满拒绝、并发上限热更新。
 */
@Component
final class WorkflowDispatchService {

    private final WorkflowRunMapper runMapper;
    private final WorkflowRunStreamService stream;
    private final ConfigService configService;
    private final WorkflowRunExecutor executor;
    private final QuotaCounterService quotaCounters;
    private final WorkflowDispatchPool poolHolder = new WorkflowDispatchPool();
    private final WorkflowDispatchPool.Host dispatchHost;

    WorkflowDispatchService(WorkflowRunMapper runMapper, WorkflowRunStreamService stream,
                            ConfigService configService, WorkflowRunExecutor executor,
                            QuotaCounterService quotaCounters) {
        this.runMapper = runMapper;
        this.stream = stream;
        this.configService = configService;
        this.executor = executor;
        this.quotaCounters = quotaCounters;
        this.dispatchHost = new WorkflowDispatchPool.Host() {
            @Override
            public int maxConcurrentRuns() {
                return configService.getInt("workflow.maxConcurrentRuns", 4);
            }

            @Override
            public int runQueueCapacity() {
                return configService.getInt("workflow.runQueueCapacity", ConfigDefaults.WORKFLOW_RUN_QUEUE_CAPACITY);
            }

            @Override
            public void onConcurrencyChanged(int want, int have) {
                // 日志已在池侧打；这里留钩子便于后续扩（如重算排队指标）
            }
        };
    }

    private ThreadPoolExecutor dispatchPool() {
        return poolHolder.pool(dispatchHost);
    }

    /**
     * 并发上限是运行时旋钮：改 {@code workflow.maxConcurrentRuns} 后直接调池，不必重启。
     */
    @PostConstruct
    void registerDispatchHotReload() {
        configService.addChangeListener(changed -> {
            if (changed == null || !changed.contains("workflow.maxConcurrentRuns")){ return; }
            poolHolder.applyConcurrency(dispatchHost,
                    Math.max(1, configService.getInt("workflow.maxConcurrentRuns", 4)));
        });
    }

    /**
     * 投递异步运行。任务启动时用<b>条件更新 queued→running</b> 占位：被取消（状态已非 queued）则直接退出——
     * 与 {@code cancelQueuedRun} 的 queued→failed 条件更新互斥，天然无竞态（不靠 Future.cancel 的时序）。
     * 队列满则拒绝并落 failed（fail-loud，不静默排队到天荒地老）。
     */
    void submitAsync(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl) {
        try {
            dispatchPool().execute(() -> {
                int started = runMapper.update(null, new LambdaUpdateWrapper<WorkflowRun>()
                        .eq(WorkflowRun::getId, run.getId())
                        .eq(WorkflowRun::getStatus, "queued")
                        .set(WorkflowRun::getStatus, "running"));
                if (started == 0){ return; }// 已被取消：状态不再是 queued
                run.setStatus("running");
                stream.publishStatus(run.getId(), "running", null);
                executor.runGraphAsync(run, ctx, row, dsl);
            });
        } catch (RejectedExecutionException e) {
            run.setStatus("failed");
            run.setError("运行队列已满（workflow.runQueueCapacity="
                    + configService.getInt("workflow.runQueueCapacity", ConfigDefaults.WORKFLOW_RUN_QUEUE_CAPACITY)
                    + "），请稍后重试");
            run.setFinishedAt(LocalDateTime.now());
            run.setDurationMs(0L);
            runMapper.updateById(run);
            quotaCounters.releaseWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId());
            stream.publishDone(run.getId(), run);
            throw new BizException("运行队列已满，请稍后重试");
        }
    }
}
