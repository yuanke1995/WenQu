package com.wenqu.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.common.ParseFatalException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.ParseTaskMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.ParseTask;
import com.wenqu.ai.vo.document.ParseDeadTaskVo;
import com.wenqu.ai.vo.document.ParseQueueStatsVo;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;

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
@Slf4j
@Component
public class ParseQueueService {

    /** 本实例的任务执行者标识：任务只由抢占它的实例执行（worker 列据此过滤） */
    private static final String WORKER_ID = workerId();

    /** 看门狗巡检间隔 */
    private static final long WATCHDOG_INTERVAL_MS = 5_000;
    /** 退避上限（秒）：指数退避封顶，避免长尾任务霸占队列 */
    private static final int MAX_BACKOFF_SEC = 300;
    /** 每轮多捞的任务数（抢不到就自然留给下一轮，减少空转 UPDATE） */
    private static final int SCAN_SLACK = 8;

    private final ParseTaskMapper parseTaskMapper;
    private final ConfigService configService;
    /** 解析执行体：DocumentService。构造注入必须 @Lazy——DocumentService 本身又注入本类，否则构造环 */
    private final DocumentService documentService;
    /** 文档行只读（解析终态通知取归属人/文件名/块数）：mapper 无状态，直接注入不参与构造环 */
    private final AiDocumentMapper aiDocumentMapper;
    /** 知识库行只读（批量失败告警取库归属人）：mapper 无状态，直接注入 */
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    /** 站内通知：解析终态（成功/终态失败）的用户可感知面。旁路语义，落库失败不影响解析收口 */
    private final NotificationService notificationService;
    /** 配置变更时（parse.embedConcurrency）按需增减许可 */
    private final Gate embedGate;

    /** 并发闸的「许可总量」（不是可用量）：热调整时与它比较，避免被在跑任务占用的许可带偏 */
    private volatile int embedPermits;

    /** 批量失败告警阈值：同库窗口内终态失败达到该数即告警一次 */
    private static final int BATCH_ALERT_THRESHOLD = 5;
    /** 批量失败告警窗口（毫秒） */
    private static final long BATCH_ALERT_WINDOW_MS = 10 * 60_000L;
    /**
     * 同库终态失败滑动窗口（kbId → 失败时刻队列）：达到阈值告警一次后清零重计，
     * 同一波故障只轰炸一条通知。内存态即可（故障窗口远小于进程生命周期；多副本各告警一条可接受）。
     */
    private final Map<String,
        java.util.concurrent.ConcurrentLinkedDeque<Long>> batchFailures = new ConcurrentHashMap<>();

    /** worker 池：并发即 parse.concurrency，队列只做提交缓冲（队列满走 CallerRuns，绝不丢任务） */
    private volatile ThreadPoolExecutor parseExecutor;
    /** 任务运行句柄：taskId → 线程/起点，看门狗据此判定超时并中断 */
    private final Map<String, TaskHandle> handles = new ConcurrentHashMap<>();
    /** 本实例在解析中的任务 id：scan 每 5s 一轮，selectMine 返回的是<b>全部</b>在跑任务——不判重的话
     *  每个新抢占都会把仍在解析的任务再投一遍，两个 worker 并发写同一文档（重复块/向量双份/embedding 翻倍） */
    private final java.util.Set<String> inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final AtomicBoolean scanning = new AtomicBoolean(false);

    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "doc-parse-watchdog");
        t.setDaemon(true);
        return t;
    });

    public ParseQueueService(ParseTaskMapper parseTaskMapper, ConfigService configService,
                             @org.springframework.context.annotation.Lazy DocumentService documentService,
                             AiDocumentMapper aiDocumentMapper,
                             com.wenqu.ai.mapper.KnowledgeBaseMapper knowledgeBaseMapper,
                             NotificationService notificationService) {
        this.parseTaskMapper = parseTaskMapper;
        this.configService = configService;
        this.documentService = documentService;
        this.aiDocumentMapper = aiDocumentMapper;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.notificationService = notificationService;
        int permits = Math.max(1,
                configService.getInt("parse.embedConcurrency", ConfigDefaults.PARSE_EMBED_CONCURRENCY));
        this.embedGate = new Gate(permits);
        this.embedPermits = permits;
    }

    // ==================== 入队 ====================

    /**
     * 登记一个解析任务（上传/重解析/网页导入统一入口）。
     * 只写库，不碰线程池、不解析，调用方在请求线程里调也毫无压力。
     *
     * @param priority 优先级（大者优先；手动重解析可临时提权插队）
     */
    public String enqueue(String docId, String kbId, int priority) {
        ParseTask task = new ParseTask();
        task.setDocId(docId);
        task.setKbId(kbId);
        task.setStatus(ParseTask.STATUS_QUEUED);
        task.setAttempt(0);
        task.setMaxAttempt(Math.max(1, ConfigDefaults.PARSE_RETRY_MAX_ATTEMPTS));
        task.setNextRunAt(LocalDateTime.now());
        task.setPriority(priority);
        task.setCreateTime(LocalDateTime.now());
        // 租户跟文档走：自动刷新这类由调度线程入队的任务没有请求身份，不显式带上就会落表默认租户，
        // 之后执行/退避/终态回收都会因租户不一致而匹配 0 行。
        AiDocument doc = aiDocumentMapper.selectById(docId);
        if (doc != null && doc.getTenantId() != null && !doc.getTenantId().isBlank()) {
            task.setTenantId(doc.getTenantId());
        }
        parseTaskMapper.insert(task);
        log.info("[PARSE-QUEUE] 入队 task={} doc={} 当前排队 {}", task.getId(), docId, queuedCount());
        return task.getId();
    }

    /** 重解析/重新上传前清掉该文档的全部既有任务行（含作废/孤儿行），由调用方随后 enqueue 一条新任务 */
    public void purgeByDoc(String docId) {
        try {
            int n = parseTaskMapper.purgeByDoc(docId);
            if (n > 0){ log.info("[PARSE-QUEUE] 已清理 doc={} 的 {} 条既有任务", docId, n); }
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 清理既有任务失败 doc={}: {}", docId, e.getMessage());
        }
    }

    /** 终态失败任务清单（文档管理页「作废」抽屉下钻用）：LEFT JOIN 文档拿文件名，文档已删的行 file_name 为 null */
    public List<ParseDeadTaskVo> deadTasks(String kbId, boolean includeNullKb) {
        try {
            return parseTaskMapper.listDead(kbId, includeNullKb).stream()
                    .map(r -> new ParseDeadTaskVo(
                            str(r.get("task_id")),
                            str(r.get("doc_id")),
                            str(r.get("kb_id")),
                            intOf(r.get("attempt")),
                            intOf(r.get("max_attempt")),
                            str(r.get("error")),
                            timeOf(r.get("finish_time")),
                            r.get("file_name") == null ? null : String.valueOf(r.get("file_name"))))
                    .toList();
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 查作废任务失败: {}", e.getMessage());
            return List.of();
        }
    }

    /** 删除一条终态失败（status=4）的解析任务行：仅用于清理已无意义的作废/孤儿任务；运行中任务不被删 */
    public int deleteTask(String taskId) {
        try {
            return parseTaskMapper.deleteDead(taskId);
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 删除任务失败 task={}: {}", taskId, e.getMessage());
            return 0;
        }
    }

    /** 取任务所属文档 ID（删除任务前校验管理权用；任务/文档已删返回 null） */
    public String getTaskDocId(String taskId) {
        try {
            ParseTask t = parseTaskMapper.selectById(taskId);
            return t == null ? null : t.getDocId();
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 查任务失败 task={}: {}", taskId, e.getMessage());
            return null;
        }
    }

    /** 该文档是否还有未结束的解析任务（启动对账靠它区分"崩溃前已入队"与"任务行丢失"） */
    public boolean hasActiveTask(String docId) {
        try {
            return parseTaskMapper.selectCount(new LambdaQueryWrapper<ParseTask>()
                    .eq(ParseTask::getDocId, docId)
                    .in(ParseTask::getStatus, ParseTask.STATUS_QUEUED, ParseTask.STATUS_RUNNING,
                            ParseTask.STATUS_RETRYABLE)) > 0;
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 查活跃任务失败 doc={}: {}", docId, e.getMessage());
            return false;
        }
    }

    // ==================== 扫描 ====================

    /**
     * 扫描器主体（由 ScheduleCenter 定时调用）：回收租约 → 抢占 → 投池。
     *
     * @return 本轮抢占投递的任务数（0=空跑，调用方据此免落执行日志）
     * <p>扫描异常刻意上抛：交给 ScheduleCenter 落失败行 + 下轮节拍重试——
     * 就地吞掉（调度侧"空跑不记"）会让 DB 故障在执行日志里毫无痕迹。
     */
    public int scan() {
        if (!scanning.compareAndSet(false, true)){ return 0; }// 上一轮未结束跳过（防重叠）// 上一轮未结束跳过（防重叠）
        syncConcurrency();                                    // 并发可热改（保持既有"保存即生效"）
        try {
            reapTimeouts();
            int limit = Math.max(1, concurrency()) * 4 + SCAN_SLACK;
            int claimed = parseTaskMapper.claimDueTasks(limit, leaseSeconds(), WORKER_ID);
            if (claimed > 0) {
                List<ParseTask> mine = parseTaskMapper.selectMine(WORKER_ID);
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
        // 在跑判重：scan 抢到任意新任务都会把 selectMine 捞出的全部在跑任务重投一遍（upload A
        // 还在解析时上传 B，A 立刻被二次提交）——两个并发 parse 各自按同一份旧块快照 insert，
        // 块与向量全量翻倍，交错时序下还会互相当 stale 清掉
        if (!inFlight.add(task.getId())){ return; }
        try {
            parseExecutor.submit(() -> runTask(task.getId(), task.getDocId(), task.getTenantId()));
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

    // ==================== 执行 ====================

    /** 任务执行壳：单一职责是「怎么对待失败」，解析本体在 DocumentService */
    private void runTask(String taskId, String docId, String tenantId) {
        long start = System.currentTimeMillis();
        handles.put(taskId, new TaskHandle(Thread.currentThread(), start));
        // 解析线程池是裸 ThreadPoolExecutor，不随任务传递身份/租户。不在这里按任务行绑租户，
        // 知识块、问答对、子块、版本快照、解析通知都会以系统身份落库 → 落到表默认租户，
        // 请求侧按租户过滤后全部不可见（预览 0 块、关键词召回丢失、通知收不到）。
        // 跑完恢复原值，池化线程复用时不把上一个任务的租户带出去。
        // 租户以文档行为准（文档是写入目标的归属真源）：自动刷新这类由调度线程入队的任务，
        // 任务行本身可能是默认租户，但文档属于哪个租户就必须写到哪个租户。
        AiDocument docRow = aiDocumentMapper.selectById(docId);
        String effectiveTenant = docRow != null && docRow.getTenantId() != null && !docRow.getTenantId().isBlank()
                ? docRow.getTenantId() : tenantId;
        String prevTenant = com.wenqu.ai.util.TenantContext.boundTenant();
        if (effectiveTenant != null && !effectiveTenant.isBlank()) {
            com.wenqu.ai.util.TenantContext.bind(effectiveTenant);
        }
        try {
            documentService.runParseTask(taskId, docId);
            parseTaskMapper.markSucceeded(taskId);
            notifyParseOutcome(docId, null);
            log.info("[PARSE-QUEUE] 任务成功 task={} doc={} 耗时 {}s", taskId, docId,
                    (System.currentTimeMillis() - start) / 1000);
        } catch (Exception e) {
            handleFailure(taskId, docId, e);
        } finally {
            com.wenqu.ai.util.TenantContext.bind(prevTenant);
            inFlight.remove(taskId);
            handles.remove(taskId);
        }
    }

    /**
     * 解析终态通知（成功 / 终态失败；retryable 中间态不通知——用户等的是结果不是过程）。
     * 接收人取文档 createdBy（后台线程无登录态，不读 RequestUser）；文档行已删（解析中删除）
     * 则没有接收对象，跳过。通知是旁路，create 内部已全捕获，失败不影响解析收口。
     */
    private void notifyParseOutcome(String docId, String error) {
        try {
            AiDocument doc = aiDocumentMapper.selectById(docId);
            if (doc == null){ return; }
            if (error == null) {
                notificationService.create(doc.getCreatedBy(), Notification.TYPE_PARSE_DONE,
                        "文档「" + doc.getFileName() + "」解析完成",
                        doc.getChunkCount() == null ? null : "共 " + doc.getChunkCount() + " 个知识块，可开始提问与检索。",
                        "kb", doc.getKbId());
            } else {
                notificationService.create(doc.getCreatedBy(), Notification.TYPE_PARSE_FAILED,
                        "文档「" + doc.getFileName() + "」解析失败",
                        error + "（重试已达上限或为不可重试错误；可在文档管理中重新解析）",
                        "kb", doc.getKbId(), "doc:" + docId, null);
                maybeAlertBatchFailure(doc);
            }
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 解析终态通知组装失败（不影响收口）doc={}: {}", docId, e.getMessage());
        }
    }

    /**
     * 同库批量解析失败告警：滑动窗口内终态失败达到 {@value #BATCH_ALERT_THRESHOLD} 个即给库归属人
     * 发一条汇总告警（单文档失败已有逐条通知，这里是"这个库在批量出问题"的聚合面——
     * 上游解析服务/embedding 网关挂掉时逐条通知会把铃铛刷满）。告警一次后窗口清零重计。
     * 旁路语义：任何异常只记 WARN，不影响解析收口。
     */
    private void maybeAlertBatchFailure(AiDocument doc) {
        try {
            String kbId = doc.getKbId();
            if (kbId == null || kbId.isBlank()){ return; }
            long now = System.currentTimeMillis();
            var window = batchFailures.computeIfAbsent(kbId, k -> new java.util.concurrent.ConcurrentLinkedDeque<>());
            window.addLast(now);
            while (!window.isEmpty() && now - window.peekFirst() > BATCH_ALERT_WINDOW_MS){ window.pollFirst(); }
            if (window.size() < BATCH_ALERT_THRESHOLD){ return; }
            window.clear();
            var kb = knowledgeBaseMapper.selectById(kbId);
            if (kb == null || kb.getCreatedBy() == null){ return; }
            notificationService.create(kb.getCreatedBy(), Notification.TYPE_PARSE_BATCH_FAILED,
                    "知识库「" + kb.getName() + "」批量解析失败",
                    "近 " + (BATCH_ALERT_WINDOW_MS / 60_000) + " 分钟内有 " + BATCH_ALERT_THRESHOLD
                            + " 个以上文档解析终态失败（最近一次：文档「" + doc.getFileName()
                            + "」），疑似解析/向量化服务异常，请检查解析服务状态。",
                    "kb", kbId, "batch:" + kbId, null);
            log.warn("[PARSE-QUEUE] 批量失败告警 kb={}（窗口内失败达 {} 个）", kbId, BATCH_ALERT_THRESHOLD);
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 批量失败告警组装失败（不影响收口）doc={}: {}", doc.getId(), e.getMessage());
        }
    }

    private void handleFailure(String taskId, String docId, Throwable e) {
        String msg = safeMessage(e);
        boolean fatal = isFatal(e);
        if (fatal) {
            parseTaskMapper.markDead(taskId, msg);
            // 文档同步落终态：致命错误在 processUpload 里已置失败；这里补的是「预检失败」等
            // 没走到 processUpload 的路径，以及偶发错误重试耗尽后仍停在「解析中」的行
            documentService.markParseFailed(docId, msg);
            notifyParseOutcome(docId, msg);   // 终态失败才通知（retryable 还有退避重试，属中间态）
            log.warn("[PARSE-QUEUE] 任务终态失败（不重试） task={} doc={}: {}", taskId, docId, msg);
        } else {
            try {
                // 退避秒数要单独留：markRetryable 返回的是 UPDATE 影响行数（恒为 1），
                // 不能拿它当退避值打日志，否则每次失败都显示「下次退避 1s」。
                int backoff = backoffSeconds(taskId);
                parseTaskMapper.markRetryable(taskId, msg, backoff);
                if (isDead(taskId)) {
                    // markRetryable 的 SQL 在 attempt 触顶时把行直接翻成 dead —— 这一刻它就是终态失败。
                    // 不补通知的话「重试耗尽」是队列里唯一不吭一声的失败口径（fatal 分支才有铃铛与批量告警）
                    documentService.markParseFailed(docId, msg);
                    notifyParseOutcome(docId, msg);
                    log.warn("[PARSE-QUEUE] 任务重试耗尽转终态 task={} doc={}: {}", taskId, docId, msg);
                } else {
                    log.warn("[PARSE-QUEUE] 任务可重试 task={} doc={}: {}（下次退避 {}s）", taskId, docId, msg, backoff);
                }
            } catch (Exception inner) {
                // markRetryable 本身失败（例如 attempt 达上限转 dead 的分支写错）→ 直接记终态，不让任务悬空
                log.error("[PARSE-QUEUE] 任务失败且无法记录退避 task={} doc={}: {}", taskId, docId, inner.getMessage());
                try {
                    parseTaskMapper.markDead(taskId, msg);
                    documentService.markParseFailed(docId, msg);
                } catch (Exception dead2) {
                    log.error("[PARSE-QUEUE] 任务失败记录落库失败 task={} doc={}: {}", taskId, docId, dead2.getMessage());
                }
            }
        }
    }

    /** 指数退避：base(默认5s) × 2^(attempt-1)，封顶 5 分钟 */
    private int backoffSeconds(String taskId) {
        Integer attempt = null;
        ParseTask t = parseTaskMapper.selectById(taskId);
        if (t != null){ attempt = t.getAttempt(); }
        int base = Math.max(1, ConfigDefaults.PARSE_RETRY_BACKOFF_SECONDS);
        int n = (attempt == null || attempt < 1 ? 1 : attempt);
        long backoff = (long) base * (1L << Math.min(n - 1, 6));
        return (int) Math.min(MAX_BACKOFF_SEC, backoff);
    }

    /** 任务是否已转终态失败（attempt 触顶后 markRetryable 会直接把行翻成 dead） */
    private boolean isDead(String taskId) {
        ParseTask t = parseTaskMapper.selectById(taskId);
        return t != null && t.getStatus() != null && t.getStatus() == ParseTask.STATUS_DEAD;
    }

    /** 终态判定：明确的格式/内容错误不重试；其余（超时/IO/OOM/上游 5xx）一律走退避重试 */
    private static boolean isFatal(Throwable e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            if (c instanceof ParseFatalException){ return true; }
        }
        return false;
    }

    private static String safeMessage(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.isBlank()){ m = e.getClass().getSimpleName(); }
        return m.length() > 480 ? m.substring(0, 480) : m;
    }

    // ==================== 看门狗 ====================

    /** 定时巡检：超过 parse.taskTimeoutMs 仍在跑的任务，中断线程（租约超时后会由 reapTimeouts 兜底回收） */
    @EventListener(ApplicationReadyEvent.class)
    public void startWatchdog() {
        watchdog.scheduleWithFixedDelay(() -> {
            try {
                long limit = taskTimeoutMillis();
                for (Map.Entry<String, TaskHandle> en : handles.entrySet()) {
                    TaskHandle h = en.getValue();
                    if (System.currentTimeMillis() - h.startedAt > limit) {
                        log.warn("[PARSE-QUEUE] 任务超时（>{}ms）中断: task={} doc={}",
                                limit, en.getKey(), h.thread.getName());
                        h.thread.interrupt();
                    }
                }
            } catch (Exception e) {
                log.warn("[PARSE-QUEUE] 看门狗巡检异常: {}", e.getMessage());
            }
        }, WATCHDOG_INTERVAL_MS, WATCHDOG_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    // ==================== 下游闸门 ====================

    /** 向量化并发闸（parse.embedConcurrency）：多文档并行解析时别把 embedding 服务打爆 */
    public void acquireEmbedPermission() {
        syncEmbedGate();
        try {
            embedGate.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ParseFatalException("向量化等待并发名额时被中断");
        }
    }

    public void releaseEmbedPermission() {
        embedGate.release();
    }

    /**
     * 并发闸按配置热调整。
     * <p><b>必须按「许可总量」比较，不能按 availablePermits()</b>：可用量在被占用时会小于总量，
     * 拿它当总量会在有任务持有时追加许可，把总量越撑越大；随后收缩分支再减就得到负数，
     * {@code Semaphore.reducePermits(负数)} 会抛<b>无 message</b> 的 IllegalArgumentException，
     * 表现为「向量化批次失败: null」整篇文档反复重试不成功（实测踩过）。
     */
    private synchronized void syncEmbedGate() {
        int want = Math.max(1, configService.getInt("parse.embedConcurrency", ConfigDefaults.PARSE_EMBED_CONCURRENCY));
        if (want > embedPermits) {
            embedGate.release(want - embedPermits);
        } else if (want < embedPermits) {
            // 参数必须为正：reducePermits 不校验语义，只管抛 IllegalArgumentException
            embedGate.reduce(embedPermits - want);
        }
        embedPermits = want;
    }

    // ==================== 配置与统计 ====================

    public int concurrency() {
        return Math.max(1, configService.getInt("parse.concurrency", 3));
    }

    /** 任务租约时长：应大于任务超时（看门狗先中断，租约只做崩溃兜底） */
    public int leaseSeconds() {
        int explicit = configService.getInt("parse.taskLeaseSeconds", 0);
        if (explicit > 0){ return explicit; }
        return (int) (taskTimeoutMillis() / 1000) + 300;
    }

    public long taskTimeoutMillis() {
        return Math.max(60_000, configService.getInt("parse.taskTimeoutMs", 30 * 60_000));
    }

    /** 队列统计（全平台口径：入队日志/背压等内部用） */
    public ParseQueueStatsVo queueStats() {
        try {
            return statsOf(parseTaskMapper.queueStats());
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 队列统计失败: {}", e.getMessage());
            return statsOf(null);
        }
    }

    /** 单库队列统计（文档管理页页头展示用）：只看当前库的任务，别的库在跑不串台 */
    public ParseQueueStatsVo queueStats(String kbId, boolean includeNullKb) {
        try {
            return statsOf(parseTaskMapper.queueStatsByKb(kbId, includeNullKb));
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 单库队列统计失败（kbId={}）: {}", kbId, e.getMessage());
            return statsOf(null);
        }
    }

    /** 统计行 → 响应体；row 为 null 按全零降级（统计失败不阻断页面） */
    private ParseQueueStatsVo statsOf(Map<String, Object> row) {
        return new ParseQueueStatsVo(
                row == null ? 0L : num(row.get("queued")),
                row == null ? 0L : num(row.get("running")),
                row == null ? 0L : num(row.get("dead")),
                capacity(),
                row == null ? null : parseExecutor.getActiveCount(),
                row == null ? null : parseExecutor.getQueue().size());
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static Integer intOf(Object v) {
        return v instanceof Number n ? n.intValue() : null;
    }

    private static java.time.LocalDateTime timeOf(Object v) {
        if (v instanceof java.time.LocalDateTime t){ return t; }
        if (v instanceof java.sql.Timestamp ts){ return ts.toLocalDateTime(); }
        return null;
    }

    /** 当前排队数（入队日志与背压判断用） */
    public long queuedCount() {
        try {
            return num(parseTaskMapper.queueStats().get("queued"));
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * 队列容量（parse.queue.capacity）：超过则上传直接拒绝并让前端等待，而不是先收下再悄悄丢解析任务。
     */
    public int capacity() {
        return Math.max(50, configService.getInt("parse.queue.capacity", 5000));
    }

    /** 是否因队列过满而应拒绝新上传 */
    public boolean isBackpressured() {
        return queuedCount() >= capacity();
    }

    private static long num(Object o) {
        if (o == null){ return 0L; }
        if (o instanceof Number n){ return n.longValue(); }
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    // ==================== 生命周期 ====================

    @PostConstruct
    void init() {
        parseExecutor = newParseExecutor(concurrency());
        log.info("[PARSE-QUEUE] 解析队列已启动 worker={} 并发={} 租约={}s 队列容量={}",
                WORKER_ID, concurrency(), leaseSeconds(), capacity());
    }

    /** 停机：停止接新任务，等 worker 池里在跑的解析自然收尾 */
    @PreDestroy
    void shutdown() {
        watchdog.shutdownNow();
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

    private ThreadPoolExecutor newParseExecutor(int c) {
        return new ThreadPoolExecutor(c, c, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(1024),
                r -> {
                    Thread t = new Thread(r, "doc-parse-" + WORKER_ID);
                    t.setDaemon(false);
                    return t;
                },
                // 兜底绝不丢任务：队列满时让提交方（扫描器）自己慢下来，下一轮再捞
                new ThreadPoolExecutor.CallerRunsPolicy());
    }

    /** 配置热更新：改 parse.concurrency 即时生效（保持既有"保存即生效"习惯） */
    public void syncConcurrency() {
        int c = concurrency();
        ThreadPoolExecutor ex = parseExecutor;
        if (ex != null && (ex.getCorePoolSize() != c || ex.getMaximumPoolSize() != c)) {
            ex.setCorePoolSize(c);
            ex.setMaximumPoolSize(c);
            log.info("[PARSE-QUEUE] 解析并发调整为 {}", c);
        }
    }

    private static final class TaskHandle {
        final Thread thread;
        final long startedAt;

        TaskHandle(Thread thread, long startedAt) {
            this.thread = thread;
            this.startedAt = startedAt;
        }
    }

    private static String workerId() {
        try {
            String host = java.net.InetAddress.getLocalHost().getHostName();
            return host + ":" + ProcessHandle.current().pid() + ":" + Long.toHexString(System.nanoTime());
        } catch (Exception e) {
            return "p" + Long.toHexString(System.nanoTime());
        }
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
