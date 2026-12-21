package com.wenqu.ai.service.document;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.parser.DocumentParser;
import com.wenqu.ai.parser.DocxParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.wenqu.ai.service.knowledge.GraphRagService;
import com.wenqu.ai.service.knowledge.KeywordIndexService;

/**
 * 解析成功收口：清理旧块、终态回写、版本快照与后续事件。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentParseCompleter {

    private final AiDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final DocumentFileStore fileStore;
    private final DocumentParseState parseState;
    private final DocumentVersionService versionService;
    private final DocumentVectorOps vectorOps;
    private final KeywordIndexService keywordIndexService;
    private final DocxParser docxParser;
    private final GraphRagService graphRagService;
    private final ApplicationEventPublisher eventPublisher;
    private final DocumentImageBackfill imageBackfill;

    /** 解析成功收口所需的全部输入。 */
    record CompleteSpec(String docId, AiDocument doc, int chunkCount, DocumentParser parser,
                        int truncatedChunks, int reused, int added, List<Knowledge> staleOld,
                        DocumentParseEnricher.EnrichResult enrich) {
    }

    void complete(CompleteSpec spec) {
        String docId = spec.docId();
        AiDocument doc = spec.doc();
        int chunkCount = spec.chunkCount();
        List<Knowledge> staleOld = spec.staleOld();
        cleanupStale(docId, staleOld);
        // 孤儿图片清扫：删除未被任何剩余知识块引用的图片文件（被删图/变更图的旧文件；未变图保留供复用块引用）
        boolean swept = fileStore.sweepOrphanImages(docId);
        // fail-loud：截断/跳过统计聚合进终态 desc（chunk.maxChunks 截断 + DocxParser 图片统计），前端状态列可见
        String doneDesc = doneDescription(spec, swept);
        parseState.update(docId, 100, doneDesc, true);
        // 终态回写只写该写的列。**不能用 updateById(doc)**：doc 是解析开始前读的那一行，
        // 全列回写会把刚由 updateProgress 落库的 parse_progress/parse_desc 覆盖回陈旧值
        // （终态描述退回「重新解析中（已入队）」）；且 updateById 走 MyBatis-Plus 的
        // NOT_NULL 策略，failReason=null 会被跳过 → 上一次的失败原因残留在已入库文档上。
        documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                .eq(AiDocument::getId, docId)
                .set(AiDocument::getChunkCount, chunkCount)
                .set(AiDocument::getStatus, 0)
                .set(AiDocument::getFailReason, null));
        doc.setChunkCount(chunkCount);
        doc.setStatus(0);
        doc.setFailReason(null);
        saveVersion(docId, doc);
        log.info("[{}] 解析成功: {} chunks", docId, chunkCount);
        // 图片描述补齐：解析中视觉调用失败/超限的图，后台补描述并回写知识块（图片语义全部进入 RAG）
        imageBackfill.backfillImageDescriptions(docId);
        // GraphRAG：库级开关开启时异步抽实体关系三元组（抽取模型与判权按库主，
        // 见 GraphRagService.extractDoc；这里传的 uid 仅作库主缺失时的兜底）
        graphRagService.onDocParsed(docId, null, "user");
        publishIndexed(docId, doc);
    }

    private void cleanupStale(String docId, List<Knowledge> staleOld) {
        // 清理未被新块匹配的旧块（内容变更的旧版本 / 被删除的段落与图片）。
        // 时机必须在向量化成功之后：若向量化失败，旧块仍保留 → hadExistingContent 回退 status=0 时内容完整可用；
        // 若提前删除，失败后旧版已毁、新版未建成，文档知识块全空（回退失效）。
        if (staleOld.isEmpty()) {
            return;
        }
        List<String> delIds = staleOld.stream().map(Knowledge::getVectorId)
                .filter(Objects::nonNull).filter(s -> !s.isBlank()).toList();
        if (!delIds.isEmpty()) {
            try {
                vectorOps.storeOf(docId).delete(delIds);
            } catch (Exception e) {
                log.warn("[{}] 增量清理旧向量失败: {}", docId, e.getMessage());
            }
        }
        for (Knowledge d : staleOld) {
            try {
                knowledgeMapper.physicalDeleteById(d.getId());
            } catch (Exception e) {
                log.warn("[{}] 增量清理旧块失败: {}", docId, e.getMessage());
            }
        }
        // 关键词索引同步：删除变更/被删块（best-effort）
        keywordIndexService.deleteChunks(staleOld.stream().map(Knowledge::getId)
                .filter(Objects::nonNull).toList());
        // 附加索引（QA 问法 + 父子子块）随块清理：漏删会残留僵尸问法/子块命中
        vectorOps.deleteExtrasByKnowledge(staleOld.stream().map(Knowledge::getId)
                .filter(Objects::nonNull).toList(), docId);
        log.info("[{}] 增量清理旧块 {} 个（内容变更/删除）", docId, staleOld.size());
    }

    private String doneDescription(CompleteSpec spec, boolean swept) {
        String doneDesc = "解析完成(保留 " + spec.reused() + " 新增 " + spec.added()
                + " 清理 " + spec.staleOld().size() + ")";
        String statsDesc = parseStatsDesc(spec.docId(), spec.truncatedChunks(), spec.parser());
        DocumentParseEnricher.EnrichResult enrich = spec.enrich();
        if (!statsDesc.isEmpty()) {
            doneDesc += "；" + statsDesc;
        }
        if (enrich.qaCount() > 0) {
            doneDesc += "；QA " + enrich.qaCount();
        }
        if (enrich.qaFailed()) {
            doneDesc += "；QA生成失败";
        }
        if (enrich.childCount() > 0) {
            doneDesc += "；子块 " + enrich.childCount();
        }
        if (enrich.childFailed()) {
            doneDesc += "；子块索引失败";
        }
        if (!swept) {
            doneDesc += "；孤儿清扫失败";
        }
        return doneDesc;
    }

    private void saveVersion(String docId, AiDocument doc) {
        // 版本管理：成功解析后版本号 +1 并保存快照
        try {
            int newVersion = (doc.getVersion() == null ? 0 : doc.getVersion()) + 1;
            doc.setVersion(newVersion);
            documentMapper.update(null, new LambdaUpdateWrapper<AiDocument>()
                    .eq(AiDocument::getId, docId)
                    .set(AiDocument::getVersion, newVersion));
            versionService.saveSnapshot(docId, newVersion);
        } catch (Exception e) {
            log.warn("[{}] 保存版本快照失败: {}", docId, e.getMessage());
        }
    }

    private void publishIndexed(String docId, AiDocument doc) {
        // 解析完成事件（工作流事件触发源 kb.docIndexed）。旁路发布——
        // 与「解析完成」通知同款语义：监听侧自兜异常，这里任何抖动都不许影响解析收口
        try {
            eventPublisher.publishEvent(new DocIndexedEvent(docId, doc.getKbId(),
                    doc.getFileName(), doc.getCreatedBy()));
        } catch (Exception ex) {
            log.warn("[{}] 解析完成事件发布失败（已忽略）: {}", docId, ex.getMessage());
        }
    }

    /**
     * 解析统计 → 终态 desc 片段（fail-loud：chunk 截断 + docx 图片截断/类型跳过/落盘失败；全 0 返回空串）。
     * 顺带清理 DocxParser 的 docId 级统计（防泄漏）。
     */
    private String parseStatsDesc(String docId, int truncatedChunks, DocumentParser parser) {
        List<String> parts = new ArrayList<>();
        if (truncatedChunks > 0) {
            parts.add("块截断" + truncatedChunks + "块");
        }
        if (parser instanceof DocxParser dp) {
            try {
                Map<String, Integer> ps = dp.statsOf(docId);
                if (ps.getOrDefault("truncated", 0) > 0) {
                    parts.add("图片截断" + ps.get("truncated") + "张");
                }
                if (ps.getOrDefault("typeSkipped", 0) > 0) {
                    parts.add("跳过不支持的图片" + ps.get("typeSkipped") + "张");
                }
                if (ps.getOrDefault("persistFailed", 0) > 0) {
                    parts.add("图片落盘失败" + ps.get("persistFailed") + "张");
                }
            } finally {
                dp.clearStats(docId);
            }
        }
        return String.join("，", parts);
    }
}
