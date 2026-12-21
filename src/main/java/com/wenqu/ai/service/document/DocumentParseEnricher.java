package com.wenqu.ai.service.document;

import com.wenqu.ai.model.Knowledge;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.KeywordIndexService;
import com.wenqu.ai.service.knowledge.QaIndexService;

/**
 * 解析附加索引：关键词索引、QA 增强索引与父子分块。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentParseEnricher {

    private final KeywordIndexService keywordIndexService;
    private final QaIndexService qaIndexService;
    private final ChildChunkService childChunkService;
    private final DocumentVectorOps vectorOps;
    private final ConfigService configService;
    private final DocumentParseState parseState;

    EnrichResult enrich(String docId, List<Knowledge> newBlocks) {
        // 关键词索引同步：向量化成功后写入本次新增/变更块（best-effort，失败可用 /search-index/reindex 修复）
        keywordIndexService.indexChunks(newBlocks);
        EnrichResult qa = enrichQa(docId, newBlocks);
        EnrichResult child = enrichChildren(docId, newBlocks);
        return new EnrichResult(qa.qaCount(), qa.qaFailed(), child.childCount(), child.childFailed());
    }

    private EnrichResult enrichQa(String docId, List<Knowledge> newBlocks) {
        // QA 增强索引（parse.qaEnabled，库级可经 parse_params 覆盖）：对新增/变更块生成问答对、按问法向量化，
        // 命中后返回来源块。best-effort：失败不回退解析结果（块本身已全量可召回），失败计入终态 desc。
        // 未变块不重生成——其问答对与向量原样保留（diff 复用语义）。
        int qaCount = 0;
        boolean qaFailed = false;
        if (!newBlocks.isEmpty() && configService.getBoolean("parse.qaEnabled", true)) {
            parseState.update(docId, 95, "生成问答对");
            try {
                qaCount = qaIndexService.generateForBlocks(docId, newBlocks, vectorOps.storeOf(docId),
                        (pct, desc) -> parseState.update(docId, 95 + Math.min(4, pct / 25), desc),
                        vectorOps.kbOwnerOfDoc(docId));
            } catch (Exception e) {
                qaFailed = true;
                log.warn("[FAIL-LOUD] [{}] QA 生成失败（块已全量可召回，不影响解析结果）: {}", docId, e.getMessage());
            }
        }
        return new EnrichResult(qaCount, qaFailed, 0, false);
    }

    private EnrichResult enrichChildren(String docId, List<Knowledge> newBlocks) {
        // 父子分块（parse.childEnabled）：超长块切子块做检索索引，命中后返回父块完整正文。
        // 纯确定性切分（无 LLM），成本仅子块 embedding；best-effort 同 QA。
        int childCount = 0;
        boolean childFailed = false;
        if (!newBlocks.isEmpty() && configService.getBoolean("parse.childEnabled", true)) {
            parseState.update(docId, 95, "生成子块索引");
            try {
                childCount = childChunkService.generateForBlocks(docId, newBlocks, vectorOps.storeOf(docId),
                        (pct, desc) -> parseState.update(docId, 95 + Math.min(4, pct / 25), desc));
            } catch (Exception e) {
                childFailed = true;
                log.warn("[FAIL-LOUD] [{}] 子块索引失败（块已全量可召回，不影响解析结果）: {}", docId, e.getMessage());
            }
        }
        return new EnrichResult(0, false, childCount, childFailed);
    }

    record EnrichResult(int qaCount, boolean qaFailed, int childCount, boolean childFailed) {
    }
}
