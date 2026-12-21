package com.wenqu.ai.service.document;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.TypeReference;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Knowledge;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 回滚快照解析与块重建：把版本快照 JSON 还原为知识块行与待写入向量库的文档（仅内存）。
 * 从 {@code DocumentRollbackExecutor} 中拆出，使快照重建的字段容错逻辑与向量/行级切换分离。
 */
@Component
@RequiredArgsConstructor
public class DocumentRollbackBlockBuilder {

    private final DocumentAclTags documentAclTags;

    /** 解析快照 JSON 并构建快照块与对应的向量文档（仅内存，不落库不动向量） */
    public RollbackBlocks build(String docId, String snapshotJson) {
        List<Map<String, Object>> snapshot = JSON.parseObject(snapshotJson,
                new TypeReference<List<Map<String, Object>>>() {});
        if (snapshot == null || snapshot.isEmpty()) {
            throw new BizException("目标版本无知识块数据");
        }
        List<Document> aiDocs = new ArrayList<>();
        List<Knowledge> rebuilt = new ArrayList<>();
        int idx = 0;
        for (Map<String, Object> item : snapshot) {
            Knowledge k = buildKnowledge(docId, item, idx++);
            aiDocs.add(buildVectorDoc(docId, k));
            rebuilt.add(k);
        }
        return new RollbackBlocks(aiDocs, rebuilt, snapshot.size());
    }

    /** 单条快照 → 知识块行（复用原 id 保持历史引用可溯源） */
    private Knowledge buildKnowledge(String docId, Map<String, Object> item, int idx) {
        // 快照字段：id/title/content/titlePath/images（缺字段按 null/空处理）
        String oldId = strOrNull(item, "id");
        String title = strOrDef(item, "title");
        String content = strOrDef(item, "content");
        String titlePath = strOrNull(item, "titlePath");
        Object imagesObj = item.get("images");
        List<String> imgList = imageList(imagesObj);

        Knowledge k = new Knowledge();
        if (oldId != null && !oldId.isBlank()){ k.setId(oldId); }
        k.setDocId(docId);
        k.setTitle(title);
        k.setContent(content);
        k.setTitlePath(titlePath);
        k.setImages(imagesObj == null ? null : JSON.toJSONString(imagesObj));
        k.setChunkIndex(idx);
        k.setContentHash(DocumentTextUtils.contentHash(title, titlePath, content, imgList));
        k.setVectorId(k.getId()); // 向量 id 与行 id 恒同（与 embedAndStore 语义一致）
        return k;
    }

    /** 知识块行 → 待写入向量库的文档（含 ACL 标签） */
    private Document buildVectorDoc(String docId, Knowledge k) {
        String titlePath = k.getTitlePath();
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("docId", docId);
        metadata.put("title", k.getTitle());
        metadata.put("knowledgeId", k.getId());
        if (titlePath != null && !titlePath.isBlank()){ metadata.put("titlePath", titlePath); }
        if (k.getImages() != null){ metadata.put("images", k.getImages()); }
        documentAclTags.putKbId(metadata, docId);
        return new Document(k.getId(),
                DocumentTextUtils.buildEmbedText(k.getTitle(), titlePath, k.getContent(), null), metadata);
    }

    private String strOrNull(Map<String, Object> item, String key) {
        Object value = item.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private String strOrDef(Map<String, Object> item, String key) {
        Object value = item.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private List<String> imageList(Object imagesObj) {
        return imagesObj instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : List.of();
    }

    /** 快照重建产物：待写入向量库的文档、待重建的 MySQL 行与快照块数 */
    public static final class RollbackBlocks {
        final List<Document> aiDocs;
        final List<Knowledge> rebuilt;
        final int snapshotSize;

        RollbackBlocks(List<Document> aiDocs, List<Knowledge> rebuilt, int snapshotSize) {
            this.aiDocs = aiDocs;
            this.rebuilt = rebuilt;
            this.snapshotSize = snapshotSize;
        }
    }
}
