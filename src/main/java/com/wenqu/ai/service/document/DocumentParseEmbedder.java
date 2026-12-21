package com.wenqu.ai.service.document;

import com.wenqu.ai.config.ConfigDefaults;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

import java.util.List;
import com.wenqu.ai.service.config.ConfigService;

/**
 * 解析向量化批次：分批写入向量库并做删除感知。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentParseEmbedder {

    private final DocumentVectorOps vectorOps;
    private final DocumentParseState parseState;
    private final ConfigService configService;
    private final DocumentParseGuard guard;

    boolean vectorize(String docId, List<Document> aiDocs) {
        // 写入向量库（embedding 接口单次请求有条数上限，需分批；每批失败自动重试 embedRetry 次）
        if (!aiDocs.isEmpty() && !vectorizeBatches(docId, aiDocs)) {
            return false;
        }
        // 删除感知：向量化后、回写状态前最后确认
        return guard.ensureAlive(docId, aiDocs);
    }

    private boolean vectorizeBatches(String docId, List<Document> aiDocs) {
        int batchSize = Math.max(1,
                configService.getInt("parse.embedBatchSize", ConfigDefaults.PARSE_EMBED_BATCH_SIZE));
        int embedRetry = Math.max(0,
                configService.getInt("parse.embedRetryCount", ConfigDefaults.PARSE_EMBED_RETRY_COUNT));
        int totalBatch = (aiDocs.size() + batchSize - 1) / batchSize;
        int batchNo = 0;
        for (int i = 0; i < aiDocs.size(); i += batchSize) {
            // 删除感知：向量化每批前检查，删除立即停止
            if (!guard.ensureAlive(docId, aiDocs)) {
                return false;
            }
            int end = Math.min(i + batchSize, aiDocs.size());
            vectorOps.vectorAddWithRetry(docId, aiDocs.subList(i, end), embedRetry,
                    (i + 1) + "-" + end + "/" + aiDocs.size());
            batchNo++;
            // 向量化进度：50 → 95（每批精确上报）
            parseState.update(docId, 50 + Math.min(45, batchNo * 45 / totalBatch), "向量化 " + end
                    + "/" + aiDocs.size());
            log.info("[{}] 向量化 {}-{} / {}", docId, i + 1, end, aiDocs.size());
        }
        return true;
    }
}
