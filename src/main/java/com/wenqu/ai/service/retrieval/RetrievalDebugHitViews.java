package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.DocumentMetaCache;
import com.wenqu.ai.service.HybridRetrievalService;
import org.springframework.ai.document.Document;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 检索调试响应条目组装：关键词命中、向量命中、合并/重排/最终上下文统一的 hitMap 与摘要截断。
 *
 * @author yuanke
 */
public final class RetrievalDebugHitViews {

    private RetrievalDebugHitViews() {
    }

    /** 关键词命中条目（含命中率/标题命中/摘要）。 */
    public static Map<String, Object> keywordHit(Knowledge k, DocumentMetaCache documentMetaCache) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("knowledgeId", k.getId());
        m.put("title", k.getTitle());
        m.put("docName", documentMetaCache.getFileName(k.getDocId()));
        m.put("hitRate", k.getTotalTerms() > 0
                ? Math.round(k.getHitTerms() * 100.0 / k.getTotalTerms()) / 100.0 : 0);
        m.put("titleHit", k.isTitleHit());
        m.put("snippet", snippet(k.getContent()));
        return m;
    }

    /** 向量命中条目：metadata 缺标题/文档 id 时按 knowledgeId 查库兜底（与 buildHit 一致）。 */
    public static Map<String, Object> vectorHit(Document doc, DocumentMetaCache documentMetaCache,
                                                KnowledgeMapper knowledgeMapper) {
        Map<String, Object> m = new LinkedHashMap<>();
        String kid = String.valueOf(doc.getId());
        Object titleObj = doc.getMetadata().get("title");
        String title = titleObj == null ? "" : String.valueOf(titleObj);
        String docId = doc.getMetadata().get("docId") == null ? ""
                : String.valueOf(doc.getMetadata().get("docId"));
        if (title.isEmpty() || docId.isEmpty()) {
            try {
                Knowledge k = knowledgeMapper.selectById(kid);
                if (k != null) {
                    if (title.isEmpty()) {
                        title = k.getTitle() == null ? "" : k.getTitle();
                    }
                    if (docId.isEmpty() && k.getDocId() != null) {
                        docId = String.valueOf(k.getDocId());
                    }
                }
            } catch (Exception ignored) {
            }
        }
        m.put("knowledgeId", kid);
        m.put("title", title);
        m.put("docName", documentMetaCache.getFileName(docId));
        m.put("score", doc.getScore() == null ? 0 : Math.round(doc.getScore() * 100.0) / 100.0);
        m.put("snippet", snippet(doc.getText()));
        return m;
    }

    /** 合并/重排/最终上下文的统一命中条目（score 保留两位、rerankScore 三位）。 */
    public static Map<String, Object> hitMap(HybridRetrievalService.Hit h, DocumentMetaCache documentMetaCache) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("knowledgeId", h.knowledgeId());
        m.put("title", h.title());
        m.put("docId", h.docId());
        m.put("chunkIndex", h.chunkIndex());
        m.put("docName", documentMetaCache.getFileName(h.docId()));
        m.put("score", Math.round(h.score() * 100.0) / 100.0);
        if (h.rerankScore() != null) {
            m.put("rerankScore", Math.round(h.rerankScore() * 1000.0) / 1000.0);
        }
        m.put("snippet", snippet(h.content()));
        return m;
    }

    /** 摘要：空白折叠为单空格，截 120 字加省略号。 */
    public static String snippet(String content) {
        if (content == null) {
            return "";
        }
        String s = content.replaceAll("\\s+", " ").trim();
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
