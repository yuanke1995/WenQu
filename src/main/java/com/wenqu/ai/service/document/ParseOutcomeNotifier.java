package com.wenqu.ai.service.document;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.service.org.NotificationService;
import lombok.extern.slf4j.Slf4j;

/**
 * 解析终态通知与同库批量失败告警（旁路语义：异常只记 WARN，不影响解析收口）。
 */
@Slf4j
final class ParseOutcomeNotifier {

    /** 批量失败告警阈值：同库窗口内终态失败达到该数即告警一次 */
    private static final int BATCH_ALERT_THRESHOLD = 5;
    /** 批量失败告警窗口（毫秒） */
    private static final long BATCH_ALERT_WINDOW_MS = 10 * 60_000L;

    private final AiDocumentMapper aiDocumentMapper;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final NotificationService notificationService;

    /**
     * 同库终态失败滑动窗口（kbId → 失败时刻队列）：达到阈值告警一次后清零重计，
     * 同一波故障只轰炸一条通知。
     */
    private final Map<String, ConcurrentLinkedDeque<Long>> batchFailures = new ConcurrentHashMap<>();

    ParseOutcomeNotifier(AiDocumentMapper aiDocumentMapper, KnowledgeBaseMapper knowledgeBaseMapper,
                         NotificationService notificationService) {
        this.aiDocumentMapper = aiDocumentMapper;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.notificationService = notificationService;
    }

    /**
     * 解析终态通知（成功 / 终态失败；retryable 中间态不通知——用户等的是结果不是过程）。
     */
    void notifyParseOutcome(String docId, String error) {
        try {
            AiDocument doc = aiDocumentMapper.selectById(docId);
            if (doc == null){ return; }
            if (error == null) {
                notificationService.create(new NotificationService.NotifyCmd(doc.getCreatedBy(),
                        Notification.TYPE_PARSE_DONE,
                        "文档「" + doc.getFileName() + "」解析完成",
                        doc.getChunkCount() == null ? null : "共 " + doc.getChunkCount() + " 个知识块，可开始提问与检索。",
                        "kb", doc.getKbId()));
            } else {
                notificationService.create(new NotificationService.NotifyCmd(doc.getCreatedBy(),
                        Notification.TYPE_PARSE_FAILED,
                        "文档「" + doc.getFileName() + "」解析失败",
                        error + "（重试已达上限或为不可重试错误；可在文档管理中重新解析）",
                        "kb", doc.getKbId(), "doc:" + docId, null));
                maybeAlertBatchFailure(doc);
            }
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 解析终态通知组装失败（不影响收口）doc={}: {}", docId, e.getMessage());
        }
    }

    /**
     * 同库批量解析失败告警：滑动窗口内终态失败达到阈值即给库归属人发一条汇总告警。
     */
    private void maybeAlertBatchFailure(AiDocument doc) {
        try {
            String kbId = doc.getKbId();
            if (kbId == null || kbId.isBlank()){ return; }
            long now = System.currentTimeMillis();
            var window = batchFailures.computeIfAbsent(kbId, k -> new ConcurrentLinkedDeque<>());
            window.addLast(now);
            while (!window.isEmpty() && now - window.peekFirst() > BATCH_ALERT_WINDOW_MS){ window.pollFirst(); }
            if (window.size() < BATCH_ALERT_THRESHOLD){ return; }
            window.clear();
            var kb = knowledgeBaseMapper.selectById(kbId);
            if (kb == null || kb.getCreatedBy() == null){ return; }
            notificationService.create(new NotificationService.NotifyCmd(kb.getCreatedBy(),
                    Notification.TYPE_PARSE_BATCH_FAILED,
                    "知识库「" + kb.getName() + "」批量解析失败",
                    "近 " + (BATCH_ALERT_WINDOW_MS / 60_000) + " 分钟内有 " + BATCH_ALERT_THRESHOLD
                            + " 个以上文档解析终态失败（最近一次：文档「" + doc.getFileName()
                            + "」），疑似解析/向量化服务异常，请检查解析服务状态。",
                    "kb", kbId, "batch:" + kbId, null));
            log.warn("[PARSE-QUEUE] 批量失败告警 kb={}（窗口内失败达 {} 个）", kbId, BATCH_ALERT_THRESHOLD);
        } catch (Exception e) {
            log.warn("[PARSE-QUEUE] 批量失败告警组装失败（不影响收口）doc={}: {}", doc.getId(), e.getMessage());
        }
    }
}
