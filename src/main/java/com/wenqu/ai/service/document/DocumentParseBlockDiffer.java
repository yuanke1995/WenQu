package com.wenqu.ai.service.document;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Chunk;
import com.wenqu.ai.model.Knowledge;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 解析增量重建：旧块按指纹匹配复用，新增/变更块入库并生成待向量化文档。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DocumentParseBlockDiffer {

    private final AiDocumentMapper documentMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final DocumentParseState parseState;
    private final DocumentParseGuard guard;

    DiffResult diffAndInsert(String docId, List<Chunk> chunks, List<Document> aiDocs, int overlap,
                             boolean[] hadExistingOut) {
        // ===== 增量更新：对比式重建 =====
        // 旧块按 content_hash 索引；内容未变的块保留 knowledgeId+向量（跳过重新 embedding）
        // 存量旧块无 hash（老版本数据）时视为全部变更 → 首次重解析等价全量重建，语义正确
        List<Knowledge> oldList = knowledgeMapper.selectList(
                new LambdaQueryWrapper<Knowledge>().eq(Knowledge::getDocId, docId));
        boolean hadExistingContent = !oldList.isEmpty();
        hadExistingOut[0] = hadExistingContent;
        // 库门字段：循环外查一次文档行拿 kbId，本方法所有新块共用（避免每块查库）
        AiDocument docRow = documentMapper.selectById(docId);
        String kbIdOfDoc = docRow == null ? null : docRow.getKbId();
        // 旧块按 content_hash 索引（同内容多块 → List，逐块一一对应出队，避免重复内容块 id 抖动）
        Map<String, List<Knowledge>> oldByHash = new HashMap<>();
        for (Knowledge ok : oldList) {
            if (ok.getContentHash() != null && !ok.getContentHash().isBlank()) {
                oldByHash.computeIfAbsent(ok.getContentHash(), k -> new ArrayList<>()).add(ok);
            }
        }
        List<Knowledge> staleOld = new ArrayList<>(oldList);  // 未被新块匹配的旧块（内容变更的旧版/被删段落）→ 清理
        List<Knowledge> newBlocks = new ArrayList<>();        // 本次新增/变更块（向量化成功后同步关键词索引）
        BlockSink blockSink = new BlockSink(docId, kbIdOfDoc, newBlocks, aiDocs);
        int reused = 0;
        int added = 0;
        int total = chunks.size();
        for (int i = 0; i < total; i++) {
            Chunk chunk = chunks.get(i);
            // 指纹 = title + 章节路径 + 净正文 + 图片（不含 overlap）：前块变动永不连锁；章节改名重嵌该章（语义正确）
            String hash = DocumentTextUtils.contentHash(chunk.title(), chunk.titlePath(), chunk.content(),
                    chunk.images());
            // 重叠尾巴：上一块净内容尾部 N 字，仅拼入 embedding 文本（向量语义衔接），不入库不进指纹
            String overlapPrefix = overlapPrefix(chunks, i, overlap);
            Knowledge match = takeMatch(oldByHash, hash);
            if (match != null) {
                // 内容未变：保留 knowledgeId + 向量；仅更新 chunkIndex
                staleOld.remove(match);
                if (match.getChunkIndex() == null || match.getChunkIndex() != i) {
                    match.setChunkIndex(i);
                    knowledgeMapper.updateById(match);
                }
                reused++;
                continue;
            }
            // 新块/变更块：入库 + 待向量化
            addNewBlock(blockSink, chunk, hash, i, overlapPrefix);
            added++;
            // 入库进度：30 → 50（每 10 块上报一次）
            if ((i + 1) % 10 == 0 || i == total - 1) {
                parseState.update(docId, 30 + Math.min(20, (i + 1) * 20 / total), "入库 " + added
                        + "（保留 " + reused + "）");
            }
            // 删除感知：入库循环内每 10 块检查，删除立即停止（不等循环结束）
            if ((i + 1) % 10 == 0 && !guard.ensureAlive(docId, aiDocs)) {
                return new DiffResult(newBlocks, staleOld, hadExistingContent, reused, added, true);
            }
        }
        // 删除感知：入库后、向量化前再查一次
        if (!guard.ensureAlive(docId, aiDocs)) {
            return new DiffResult(newBlocks, staleOld, hadExistingContent, reused, added, true);
        }
        return new DiffResult(newBlocks, staleOld, hadExistingContent, reused, added, false);
    }

    /** 新块落库/待向量化收集所需的上下文。 */
    private record BlockSink(String docId, String kbIdOfDoc, List<Knowledge> newBlocks, List<Document> aiDocs) {
    }

    private void addNewBlock(BlockSink sink, Chunk chunk, String hash, int index, String overlapPrefix) {
        Knowledge knowledge = newBlock(sink.docId(), chunk, hash, index);
        knowledgeMapper.insert(knowledge);
        knowledge.setVectorId(knowledge.getId());
        knowledgeMapper.updateById(knowledge);
        sink.aiDocs().add(buildVectorDocument(knowledge, chunk, overlapPrefix, sink.kbIdOfDoc()));
        sink.newBlocks().add(knowledge);
    }

    private String overlapPrefix(List<Chunk> chunks, int index, int overlap) {
        if (overlap <= 0 || index <= 0) {
            return "";
        }
        String prevContent = chunks.get(index - 1).content();
        if (prevContent.isEmpty()) {
            return "";
        }
        String tail = prevContent.length() <= overlap
                ? prevContent : prevContent.substring(prevContent.length() - overlap);
        return tail.replaceAll("\\[图片[^\\]]*\\]", " ").trim();
    }

    private Knowledge takeMatch(Map<String, List<Knowledge>> oldByHash, String hash) {
        List<Knowledge> bucket = oldByHash.get(hash);
        if (bucket == null || bucket.isEmpty()) {
            return null;
        }
        Knowledge match = bucket.remove(bucket.size() - 1);
        if (bucket.isEmpty()) {
            oldByHash.remove(hash);
        }
        return match;
    }

    private Knowledge newBlock(String docId, Chunk chunk, String hash, int index) {
        Knowledge knowledge = new Knowledge();
        knowledge.setDocId(docId);
        knowledge.setTitle(chunk.title());
        knowledge.setContent(chunk.content());
        knowledge.setTitlePath(chunk.titlePath());
        knowledge.setImages(chunk.images().isEmpty() ? null : JSON.toJSONString(chunk.images()));
        knowledge.setChunkIndex(index);
        knowledge.setContentHash(hash);
        return knowledge;
    }

    private Document buildVectorDocument(Knowledge knowledge, Chunk chunk, String overlapPrefix,
                                         String kbIdOfDoc) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("docId", knowledge.getDocId());
        metadata.put("title", chunk.title());
        metadata.put("knowledgeId", knowledge.getId());
        if (chunk.titlePath() != null && !chunk.titlePath().isBlank()) {
            metadata.put("titlePath", chunk.titlePath());
        }
        if (!chunk.images().isEmpty()) {
            metadata.put("images", JSON.toJSONString(chunk.images()));
        }
        if (kbIdOfDoc != null && !kbIdOfDoc.isBlank()) {
            metadata.put(DocumentAclTags.FIELD_KB_ID, kbIdOfDoc);
        }
        return new Document(knowledge.getId(),
                DocumentTextUtils.buildEmbedText(chunk.title(), chunk.titlePath(), chunk.content(),
                        overlapPrefix), metadata);
    }

    record DiffResult(List<Knowledge> newBlocks, List<Knowledge> staleOld, boolean hadExistingContent,
                      int reused, int added, boolean aborted) {
    }
}
