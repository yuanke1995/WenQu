package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.model.Knowledge;
import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.document.DocumentAclTags;
import com.wenqu.ai.service.document.DocumentTextUtils;

/**
 * 知识块 → 向量文档的元数据装配（单块入库 / 按库重嵌 / 跨库迁移共用同一套字段口径）。
 */
public final class KnowledgeVectorDocs {

    private KnowledgeVectorDocs() {
    }

    private static Map<String, Object> baseMetadata(Knowledge k) {
        Map<String, Object> metadata = new HashMap<>();
        if (k.getDocId() != null) {
            metadata.put("docId", k.getDocId());
        }
        metadata.put("title", k.getTitle() == null ? "" : k.getTitle());
        metadata.put("knowledgeId", k.getId());
        if (k.getTitlePath() != null && !k.getTitlePath().isBlank()) {
            metadata.put("titlePath", k.getTitlePath());
        }
        if (k.getImages() != null) {
            metadata.put("images", k.getImages());
        }
        return metadata;
    }

    /** 单知识块文档（手动新增知识块路径：库归属由 ACL 标签补齐）。 */
    static Document single(Knowledge k, String content, DocumentAclTags aclTags) {
        Map<String, Object> metadata = baseMetadata(k);
        aclTags.putKbId(metadata, k.getDocId());
        return new Document(k.getId(),
                DocumentTextUtils.buildEmbedText(k.getTitle(), k.getTitlePath(), content, null), metadata);
    }

    /** 按库重嵌的整批文档（库门字段直接写 kbId，无需逐块查文档行）。 */
    public static List<Document> batch(List<Knowledge> batch, String kbId) {
        List<Document> docs = new ArrayList<>(batch.size());
        for (Knowledge k : batch) {
            Map<String, Object> metadata = baseMetadata(k);
            metadata.put(DocumentAclTags.FIELD_KB_ID, kbId);
            docs.add(new Document(k.getId(),
                    DocumentTextUtils.buildEmbedText(k.getTitle(), k.getTitlePath(), k.getContent(), null),
                    metadata));
        }
        return docs;
    }

    /** 跨库迁移的文档（按目标库写入，不带旧库门字段）。 */
    public static List<Document> forMigration(List<Knowledge> rows) {
        List<Document> docs = new ArrayList<>(rows.size());
        for (Knowledge k : rows) {
            docs.add(new Document(k.getId(),
                    DocumentTextUtils.buildEmbedText(k.getTitle(), k.getTitlePath(), k.getContent(), null),
                    baseMetadata(k)));
        }
        return docs;
    }

    public static List<String> vectorIds(List<Knowledge> rows) {
        return rows.stream().map(Knowledge::getVectorId)
                .filter(v -> v != null && !v.isBlank()).toList();
    }
}
