package com.wenqu.ai.service.document;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.DocIndexedOutboxMapper;
import com.wenqu.ai.model.DocIndexedOutbox;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 文档解析完成事件（kb.docIndexed）持久化 outbox：与解析收口同事务落行，提交后即时投递；
 * 失败按指数退避重试，进程中断由周期任务补投。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocIndexedOutboxService {

    private static final int MAX_ATTEMPTS = 10;
    private static final int BATCH = 50;

    private final DocIndexedOutboxMapper mapper;
    private final ApplicationEventPublisher publisher;

    /** 事务内登记一条待投递事件（由解析收口事务调用，提交前落库）。 */
    public String record(String docId, String kbId, String docTitle, String uid) {
        DocIndexedOutbox row = new DocIndexedOutbox();
        row.setId(UUID.randomUUID().toString().replace("-", ""));
        row.setDocId(docId);
        row.setKbId(kbId);
        row.setDocTitle(docTitle);
        row.setUid(uid);
        row.setStatus("pending");
        row.setAttempts(0);
        row.setNextRetryAt(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        mapper.insert(row);
        return row.getId();
    }

    /** 投递所有到期 pending 行；返回本轮成功投递数。 */
    public int dispatchDue() {
        List<DocIndexedOutbox> rows = mapper.selectDue(BATCH);
        if (rows == null || rows.isEmpty()){ return 0; }
        int delivered = 0;
        for (DocIndexedOutbox row : rows) {
            if (deliver(row)){ delivered++; }
        }
        return delivered;
    }

    private boolean deliver(DocIndexedOutbox row) {
        try {
            publisher.publishEvent(new DocIndexedEvent(row.getDocId(), row.getKbId(),
                    row.getDocTitle(), row.getUid()));
            row.setStatus("done");
            row.setFinishTime(LocalDateTime.now());
            row.setLastError(null);
            mapper.updateById(row);
            return true;
        } catch (Exception e) {
            int attempts = (row.getAttempts() == null ? 0 : row.getAttempts()) + 1;
            row.setAttempts(attempts);
            row.setLastError(clip(e.getMessage(), 500));
            row.setNextRetryAt(LocalDateTime.now().plusSeconds(backoffSeconds(attempts)));
            if (attempts >= MAX_ATTEMPTS) {
                row.setStatus("failed");
                row.setFinishTime(LocalDateTime.now());
                log.error("[OUTBOX] kb.docIndexed 投递重试耗尽 doc={} attempts={}: {}",
                        row.getDocId(), attempts, e.getMessage());
            } else {
                row.setStatus("pending");
                log.warn("[OUTBOX] kb.docIndexed 投递失败将重试 doc={} attempts={}: {}",
                        row.getDocId(), attempts, e.getMessage());
            }
            try {
                mapper.updateById(row);
            } catch (Exception updateFailed) {
                log.warn("[OUTBOX] 更新重试状态失败 doc={}: {}", row.getDocId(), updateFailed.getMessage());
            }
            return false;
        }
    }

    private static int backoffSeconds(int attempts) {
        return (int) Math.min(300L, 10L * (1L << Math.min(attempts - 1, 5)));
    }

    private static String clip(String s, int max) {
        if (s == null){ return null; }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
