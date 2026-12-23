package com.wenqu.ai.service.document;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.ParseTaskMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.ParseTask;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.document.ParseQueueStatsVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 解析任务执行编排：扫描抢占、投池判重、租户绑定执行、看门狗与线程池生命周期。
 */
@Slf4j
final class ParseTaskRunner {

    /** 每轮多捞的任务数（抢不到就自然留给下一轮，减少空转 UPDATE） */
    private static final int SCAN_SLACK = 8;

    private final ParseTaskMapper parseTaskMapper;
    private final DocumentService documentService;
    private final AiDocumentMapper aiDocumentMapper;
    private final ParseQueueSettings settings;
    private final ParseTaskStore store;
    private final ParseOutcomeNotifier notifier;
    private final ParseTaskFailureHandler failureHandler;
    private final ParseTaskWatchdog watchdog;
    private final ParseWorkerPool pool;

    /** 本实例的任务执行者标识 */
    private final String workerId = ParseWorkerPool.workerId();

    /** 本实例在解析中的任务 id：scan 每 5s 一轮，避免仍在解析的任务被重复投递 */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    /** 入队触发的即时扫描去抖标记（延迟很短，合并同批入队）。 */
    private final AtomicBoolean kickQueued = new AtomicBoolean();

    ParseTaskRunner(ParseTaskMapper parseTaskMapper, DocumentService documentService,
                    AiDocumentMapper aiDocumentMapper, KnowledgeBaseMapper knowledgeBaseMapper,
                    NotificationService notificationService, ParseQueueSettings settings,
                    ParseTaskStore store) {
        this.parseTaskMapper = parseTaskMapper;
        this.documentService = documentService;
        this.aiDocumentMapper = aiDocumentMapper;
        this.settings = settings;
        this.store = store;
        this.notifier = new ParseOutcomeNotifier(aiDocumentMapper, knowledgeBaseMapper, notificationService);
        this.failureHandler = new ParseTaskFailureHandler(parseTaskMapper, documentService, notifier);
        this.watchdog = new ParseTaskWatchdog(settings);
        this.pool = new ParseWorkerPool();
    }

    void init() {
        pool.start(settings.concurrency(), workerId);
        log.info("[PARSE-QUEUE] 解析队列已启动 worker={} 并发={} 租约={}s 队列容量={}",
                workerId, settings.concurrency(), settings.leaseSeconds(), settings.capacity());
    }

    void startWatchdog() {
        watchdog.start();
    }

    /** 停机：停止看门狗并等 worker 池里在跑的解析自然收尾 */
    void shutdown() {
        watchdog.shutdown();
        pool.shutdown();
    }

    void syncConcurrency() {
        pool.syncConcurrency(settings.concurrency());
    }

    /** 入队后立刻触发一次扫描（短延迟去抖），5s 周期扫描保留为对账兜底。 */
    void kick() {
        if (!kickQueued.compareAndSet(false, true)){ return; }
        watchdog.scheduleOnce(() -> {
            kickQueued.set(false);
            try {
                scan();
            } catch (Exception e) {
                log.warn("[PARSE-QUEUE] 入队触发扫描失败（交给周期扫描）: {}", e.getMessage());
            }
        }, 50L);
    }

    ParseQueueStatsVo queueStats() {
        return store.queueStats(settings.capacity(), pool.activeCount(), pool.queueSize());
    }

    ParseQueueStatsVo queueStats(String kbId, boolean includeNullKb) {
        return store.queueStats(kbId, includeNullKb, settings.capacity(), pool.activeCount(), pool.queueSize());
    }

    /**
     * 扫描器主体（由 ScheduleCenter 定时调用）：回收租约 → 抢占 → 投池。
     *
     * @return 本轮抢占投递的任务数（0=空跑，调用方据此免落执行日志）
     */
    int scan() {
        if (!scanning.compareAndSet(false, true)){ return 0; }
        syncConcurrency();                                    // 并发可热改（保持既有"保存即生效"）
        try {
            reapTimeouts();
            int limit = Math.max(1, settings.concurrency()) * 4 + SCAN_SLACK;
            int claimed = parseTaskMapper.claimDueTasks(limit, settings.leaseSeconds(), workerId);
            if (claimed > 0) {
                var mine = parseTaskMapper.selectMine(workerId);
                log.info("[PARSE-QUEUE] 本轮抢占 {} 个任务（在跑 {}）", claimed, mine.size());
                for (ParseTask task : mine) {
                    submit(task);
                }
            }
            return claimed;
        } finally {
            scanning.set(false);
        }
    }

    private void submit(ParseTask task) {
        // 在跑判重：scan 抢到任意新任务都会把 selectMine 捞出的全部在跑任务重投一遍
        if (!inFlight.add(task.getId())){ return; }
        try {
            pool.submit(() -> runTask(task.getId(), task.getDocId(), task.getTenantId()));
        } catch (RejectedExecutionException e) {
            inFlight.remove(task.getId());
            // CallerRunsPolicy 基本不会抛（除线程池已 shutdown）；真抛了说明任务手上是有的，
            // 原样退回可重试（退避 5s）等下一轮——落了库的任务绝不丢弃
            log.warn("[PARSE-QUEUE] 线程池拒绝任务 task={} doc={}，退回队列下轮再试", task.getId(), task.getDocId());
            parseTaskMapper.markRetryable(task.getId(), "解析线程池瞬时不可用，已退回队列", 5);
        }
    }

    /** 租约回收：把跑飞的任务（进程崩溃/线程卡死）收回待执行队列 */
    private void reapTimeouts() {
        try {
            int revoked = parseTaskMapper.revokeExpiredLeases();
            if (revoked > 0) {
                log.warn("[PARSE-QUEUE] 租约过期回收 {} 个任务（崩溃/卡死），退回队列等待重跑", revoked);
            }
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 租约回收失败（下轮重试）: {}", e.getMessage());
        }
    }

    /** 任务执行壳：单一职责是「怎么对待失败」，解析本体在 DocumentService */
    private void runTask(String taskId, String docId, String tenantId) {
        long start = System.currentTimeMillis();
        watchdog.register(taskId, start);
        // 解析线程池是裸 ThreadPoolExecutor，不随任务传递身份/租户。不在这里按任务行绑租户，
        // 知识块、问答对、子块、版本快照、解析通知都会以系统身份落库 → 落到表默认租户，
        // 请求侧按租户过滤后全部不可见（预览 0 块、关键词召回丢失、通知收不到）。
        // 跑完恢复原值，池化线程复用时不把上一个任务的租户带出去。
        // 租户以文档行为准（文档是写入目标的归属真源）。
        AiDocument docRow = aiDocumentMapper.selectById(docId);
        String effectiveTenant = docRow != null && docRow.getTenantId() != null && !docRow.getTenantId().isBlank()
                ? docRow.getTenantId() : tenantId;
        String prevTenant = TenantContext.boundTenant();
        if (effectiveTenant != null && !effectiveTenant.isBlank()) {
            TenantContext.bind(effectiveTenant);
        }
        try {
            documentService.runParseTask(taskId, docId);
            parseTaskMapper.markSucceeded(taskId);
            notifier.notifyParseOutcome(docId, null);
            log.info("[PARSE-QUEUE] 任务成功 task={} doc={} 耗时 {}s", taskId, docId,
                    (System.currentTimeMillis() - start) / 1000);
        } catch (Exception e) {
            failureHandler.handleFailure(taskId, docId, e);
        } finally {
            TenantContext.bind(prevTenant);
            inFlight.remove(taskId);
            watchdog.unregister(taskId);
        }
    }
}
