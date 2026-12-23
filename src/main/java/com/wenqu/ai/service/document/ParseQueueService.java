package com.wenqu.ai.service.document;

import java.util.List;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.ParseTaskMapper;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.vo.document.ParseDeadTaskVo;
import com.wenqu.ai.vo.document.ParseQueueStatsVo;

/**
 * 文档解析持久化任务队列。
 * <p>
 * **为什么必须有这张表**：任务落盘后队列可以随便排、重启也不丢、失败还能退避重试；
 * 不落盘就只能在拥塞时丢掉解析任务。
 * <p>
 * 链路（与 Sidekiq / Celery / Hangfire 同构，Dify / Coze / FastGPT 的索引队列也是这个形态）：
 * <pre>
 * 上传登记（落盘+建文档+插任务行，立即 202）
 *   → 扫描器定时抢占（单行 UPDATE 原子 CAS，天然支持多实例，不需要 Redis 锁）
 *   → 投给固定并发的 worker 池（parse.concurrency）
 *   → 执行：解析 → 向量化 → 写回文档状态
 *   → 成功 / 可重试（指数退避回队）/ 终态失败（dead）
 *   → 租约(lease)过期或看门狗超时 → 自动回收回 queued（覆盖崩溃、卡死）
 * </pre>
 * 多线必须配合下游闸门（OCR 版面引擎、图片视觉、embedding），否则并发只是把任务堆在闸门门口排队：
 * OcrEngineGate 按引擎限并发、图片描述并发为平台固定值、本类的 embedGate 管向量化。
 *
 * @author yuanke
 */
@Component
public class ParseQueueService {

    private final ParseQueueSettings settings;
    private final ParseTaskStore store;
    private final ParseTaskRunner runner;

    public ParseQueueService(ParseTaskMapper parseTaskMapper, ConfigService configService,
                             @org.springframework.context.annotation.Lazy DocumentService documentService,
                             AiDocumentMapper aiDocumentMapper,
                             KnowledgeBaseMapper knowledgeBaseMapper,
                             NotificationService notificationService) {
        this.settings = new ParseQueueSettings(configService);
        this.store = new ParseTaskStore(parseTaskMapper, aiDocumentMapper);
        this.runner = new ParseTaskRunner(parseTaskMapper, documentService, aiDocumentMapper,
                knowledgeBaseMapper, notificationService, settings, store);
    }

    // ===== 入队 =====

    /**
     * 登记一个解析任务（上传/重解析/网页导入统一入口）。
     *
     * @param priority 优先级（大者优先；手动重解析可临时提权插队）
     */
    public String enqueue(String docId, String kbId, int priority) {
        String taskId = store.enqueue(docId, kbId, priority);
        triggerScanAfterCommit();
        return taskId;
    }

    /** 入队后立刻触发扫描（有事务则等提交后）；周期扫描保留为崩溃对账兜底。 */
    private void triggerScanAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    runner.kick();
                }
            });
        } else {
            runner.kick();
        }
    }

    /** 重解析/重新上传前清掉该文档的全部既有任务行（含作废/孤儿行） */
    public void purgeByDoc(String docId) {
        store.purgeByDoc(docId);
    }

    /** 终态失败任务清单（文档管理页「作废」抽屉下钻用） */
    public List<ParseDeadTaskVo> deadTasks(String kbId, boolean includeNullKb) {
        return store.deadTasks(kbId, includeNullKb);
    }

    /** 删除一条终态失败（status=4）的解析任务行：运行中任务不被删 */
    public int deleteTask(String taskId) {
        return store.deleteTask(taskId);
    }

    /** 取任务所属文档 ID（任务/文档已删返回 null） */
    public String getTaskDocId(String taskId) {
        return store.getTaskDocId(taskId);
    }

    /** 该文档是否还有未结束的解析任务 */
    public boolean hasActiveTask(String docId) {
        return store.hasActiveTask(docId);
    }

    // ===== 扫描 =====

    /**
     * 扫描器主体（由 ScheduleCenter 定时调用）：回收租约 → 抢占 → 投池。
     *
     * @return 本轮抢占投递的任务数（0=空跑，调用方据此免落执行日志）
     */
    public int scan() {
        return runner.scan();
    }

    // ===== 看门狗 =====

    /** 定时巡检：超过 parse.taskTimeoutMs 仍在跑的任务，中断线程 */
    @EventListener(ApplicationReadyEvent.class)
    public void startWatchdog() {
        runner.startWatchdog();
    }

    // ===== 下游闸门 =====

    /** 向量化并发闸（parse.embedConcurrency）：多文档并行解析时别把 embedding 服务打爆 */
    public void acquireEmbedPermission() {
        settings.acquireEmbedPermission();
    }

    public void releaseEmbedPermission() {
        settings.releaseEmbedPermission();
    }

    /** 并发闸配置热调整（测试经反射调用；实现委托到 {@link ParseQueueSettings}）。 */
    private void syncEmbedGate() {
        settings.syncEmbedGate();
    }

    // ===== 配置与统计 =====

    public int concurrency() {
        return settings.concurrency();
    }

    /** 任务租约时长：应大于任务超时（看门狗先中断，租约只做崩溃兜底） */
    public int leaseSeconds() {
        return settings.leaseSeconds();
    }

    public long taskTimeoutMillis() {
        return settings.taskTimeoutMillis();
    }

    /** 队列统计（全平台口径：入队日志/背压等内部用） */
    public ParseQueueStatsVo queueStats() {
        return runner.queueStats();
    }

    /** 单库队列统计（文档管理页页头展示用）：只看当前库的任务，别的库在跑不串台 */
    public ParseQueueStatsVo queueStats(String kbId, boolean includeNullKb) {
        return runner.queueStats(kbId, includeNullKb);
    }

    /** 当前排队数（入队日志与背压判断用） */
    public long queuedCount() {
        return store.queuedCount();
    }

    /**
     * 队列容量（parse.queue.capacity）：超过则上传直接拒绝并让前端等待，而不是先收下再悄悄丢解析任务。
     */
    public int capacity() {
        return settings.capacity();
    }

    /** 是否因队列过满而应拒绝新上传 */
    public boolean isBackpressured() {
        return queuedCount() >= capacity();
    }

    // ===== 生命周期 =====

    @PostConstruct
    void init() {
        runner.init();
    }

    /** 停机：停止接新任务，等 worker 池里在跑的解析自然收尾 */
    @PreDestroy
    void shutdown() {
        runner.shutdown();
    }

    /** 配置热更新：改 parse.concurrency 即时生效（保持既有"保存即生效"习惯） */
    public void syncConcurrency() {
        runner.syncConcurrency();
    }
}
