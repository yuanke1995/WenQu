package com.wenqu.ai.service.document;

import com.wenqu.ai.common.ParseFatalException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.ParseTaskMapper;
import com.wenqu.ai.model.ParseTask;
import lombok.extern.slf4j.Slf4j;

/**
 * 解析任务失败收口：终态判定、退避重试、终态失败标记与通知。
 */
@Slf4j
final class ParseTaskFailureHandler {

    /** 退避上限（秒）：指数退避封顶，避免长尾任务霸占队列 */
    private static final int MAX_BACKOFF_SEC = 300;

    private final ParseTaskMapper parseTaskMapper;
    private final DocumentService documentService;
    private final ParseOutcomeNotifier notifier;

    ParseTaskFailureHandler(ParseTaskMapper parseTaskMapper, DocumentService documentService,
                            ParseOutcomeNotifier notifier) {
        this.parseTaskMapper = parseTaskMapper;
        this.documentService = documentService;
        this.notifier = notifier;
    }

    void handleFailure(String taskId, String docId, Throwable e) {
        String msg = safeMessage(e);
        boolean fatal = isFatal(e);
        if (fatal) {
            parseTaskMapper.markDead(taskId, msg);
            // 文档同步落终态：致命错误在 processUpload 里已置失败；这里补的是「预检失败」等
            // 没走到 processUpload 的路径，以及偶发错误重试耗尽后仍停在「解析中」的行
            documentService.markParseFailed(docId, msg);
            notifier.notifyParseOutcome(docId, msg);   // 终态失败才通知（retryable 还有退避重试，属中间态）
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
                    notifier.notifyParseOutcome(docId, msg);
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
}
