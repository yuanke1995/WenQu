package com.wenqu.ai.service.retrieval;

import com.wenqu.ai.model.Knowledge;
import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 检索命中对象的构建与归一（从 {@link HybridRetrievalService} 抽出的纯函数）。
 *
 * <p>无 IO、无状态：向量文档 / 知识块 → {@code Hit}，附加索引命中合并，阈值归一化，
 * metadata 兜底。RedisVectorStore 可能丢弃 metadata，这里的兜底口径集中一处。
 */
public final class RetrievalHitFactory {

    private RetrievalHitFactory() {}

    /**
     * 附加索引命中构建（QA 问法 / 父子子块）：附加向量只负责把命中路由到来源块——
     * title/content/图片/章节路径全部取块本身（问法/切片文本不进上下文不进引用），
     * 与直接命中该块的可引用性完全一致
     */
    public static HybridRetrievalService.Hit buildAugHit(Document doc, Knowledge k, String kid, double score,
        String kbId) {
        String docId = RetrievalEligibilityService.metadataDocId(doc);
        if (docId == null || docId.isEmpty()) {
            docId = k.getDocId() == null ? "" : String.valueOf(k.getDocId());
        }
        List<String> images = (k.getImages() == null || k.getImages().isBlank())
                ? List.of() : com.alibaba.fastjson2.JSON.parseArray(k.getImages(), String.class);
        return new HybridRetrievalService.Hit(kid, docId, k.getTitle(), k.getContent(), images,
            score,
                k.getChunkIndex(),
                k.getTitlePath(), null, kbId);
    }

    public static HybridRetrievalService.Hit buildHit(Document doc, Knowledge k, String kid, double score,
        String kbId) {
        Map<String, Object> md = doc.getMetadata();
        String docId = RetrievalEligibilityService.metadataDocId(doc);
        String title = md.get("title") == null ? "" : String.valueOf(md.get("title"));
        List<String> images = imagesFromMd(md);
        Integer chunkIndex = null;
        String titlePath = null;
        // RedisVectorStore 可能丢弃 metadata（docId/title/images 均可能为空），用批量加载的知识块兜底
        if (k != null) {
            docId = docId == null || docId.isEmpty() ? String.valueOf(k.getDocId()) : docId;
            title = title.isEmpty() ? k.getTitle() : title;
            chunkIndex = k.getChunkIndex();
            titlePath = k.getTitlePath();
            images = images.isEmpty() ? imagesOf(k) : images;
        }
        if (titlePath == null || titlePath.isBlank()) {
            Object tp = md.get("titlePath");
            titlePath = tp == null ? null : String.valueOf(tp);
        }
        if (docId == null){ docId = ""; }
        return new HybridRetrievalService.Hit(kid, docId, title, doc.getText(), images, score, chunkIndex, titlePath,
                null, kbId);
    }

    /** 知识块登记的图片清单（解析失败按无图）。 */
    private static List<String> imagesOf(Knowledge k) {
        if (k.getImages() == null || k.getImages().isBlank()){ return List.of(); }
        try {
            return com.alibaba.fastjson2.JSON.parseArray(k.getImages(), String.class);
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 向量命中自带的库门字段（DocumentAclTags.FIELD_KB_ID）；RedisVectorStore 可能丢 metadata，调用方须兜底 */
    public static String metadataKbId(Document doc) {
        Object v = doc.getMetadata().get("kbId");
        return v == null ? null : String.valueOf(v);
    }

    /**
     * 阈值归一化：低于该库阈值记 0，1.0 为满分。
     * <p>{@code vt} 由参数解析层钳在 0~0.99，分母不会为 0；包级可见便于单测直接钉住口径。
     */
    public static double normalizeScore(double score, double vt) {
        return Math.max(0, (score - vt) / (1.0 - vt));
    }

    /** 关键词命中并入已有向量命中：保留向量侧标题/正文/图片，补 docId 与章节路径（双命中叠加） */
    public static HybridRetrievalService.Hit mergeHit(HybridRetrievalService.Hit oldHit,
        HybridRetrievalService.Hit newHit) {
        return new HybridRetrievalService.Hit(oldHit.knowledgeId(),
                oldHit.docId() == null || oldHit.docId().isBlank() ? newHit.docId() : oldHit.docId(),
                oldHit.title(), oldHit.content(), oldHit.images(),
                0, // 融合分在最后一步按块所属库的权重合成
                oldHit.chunkIndex() == null ? newHit.chunkIndex() : oldHit.chunkIndex(),
                oldHit.titlePath() == null ? newHit.titlePath() : oldHit.titlePath(),
                null,
                oldHit.kbId() == null || oldHit.kbId().isBlank() ? newHit.kbId() : oldHit.kbId());
    }

    public static HybridRetrievalService.Hit buildHit(Knowledge k, double score, String kbId) {
        List<String> images = new ArrayList<>();
        if (k.getImages() != null && !k.getImages().isBlank()) {
            try {
                images = com.alibaba.fastjson2.JSON.parseArray(k.getImages(), String.class);
            } catch (Exception e) {
                images = List.of();
            }
        }
        return new HybridRetrievalService.Hit(String.valueOf(k.getId()), String.valueOf(k.getDocId()),
                k.getTitle(), k.getContent(), images, score, k.getChunkIndex(), k.getTitlePath(), null, kbId);
    }

    private static List<String> imagesFromMd(Map<String, Object> md) {
        Object v = md.get("images");
        if (v == null){ return List.of(); }
        try {
            return com.alibaba.fastjson2.JSON.parseArray(String.valueOf(v), String.class);
        } catch (Exception e) {
            return List.of();
        }
    }
}
