package com.wenqu.ai.service.knowledge;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.service.DocumentMetaCache;
import com.wenqu.ai.service.KeywordExtractor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 跨文档搜索知识块：关键词多词 LIKE（放大窗口取候选）→ 按可见文档过滤 → 裁回 limit（最大 50）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class KnowledgeSearchService {

    private final KnowledgeAccessGuard guard;
    private final KnowledgeMapper knowledgeMapper;
    private final AiDocumentMapper documentMapper;
    private final DocumentMetaCache documentMetaCache;
    private final KeywordExtractor keywordExtractor;

    /** 按关键词搜索知识块；命中按请求者可见文档过滤。 */
    public List<Map<String, Object>> search(String keyword, Integer limit) {
        if (keyword == null || keyword.isBlank()) {
            throw new BizException("请输入关键词");
        }
        List<String> extracted = new ArrayList<>(keywordExtractor.extract(keyword));
        if (extracted.isEmpty()) {
            extracted.add(keyword.trim());
        }
        final List<String> terms = extracted.size() > 5 ? new ArrayList<>(extracted.subList(0, 5)) : extracted;
        // 普通用户先按放大窗口取候选，再按可见文档过滤后裁回 limit（DB LIMIT 在过滤前直接 50 会漏）
        int fetch = Math.min(Math.max(1, limit) * 4, 200);
        QueryWrapper<Knowledge> wrapper = new QueryWrapper<Knowledge>().last("LIMIT " + fetch);
        wrapper.and(w -> {
            for (int i = 0; i < terms.size(); i++) {
                if (i > 0) {
                    w.or();
                }
                String term = terms.get(i);
                w.and(t -> t.like("content", term).or().like("title", term));
            }
        });
        List<Knowledge> hits = filterReadable(knowledgeMapper.selectList(wrapper));
        if (hits.size() > limit) {
            hits = hits.subList(0, Math.min(Math.max(1, limit), 50));
        }
        return hits.stream().map(this::row).toList();
    }

    private List<Knowledge> filterReadable(List<Knowledge> hits) {
        Set<String> docIds = new HashSet<>();
        for (Knowledge k : hits) {
            if (k.getDocId() != null && !k.getDocId().isBlank()) {
                docIds.add(k.getDocId());
            }
        }
        Map<String, AiDocument> docById = new LinkedHashMap<>();
        if (!docIds.isEmpty()) {
            for (AiDocument d : documentMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                    .in(AiDocument::getId, docIds))) {
                docById.put(d.getId(), d);
            }
        }
        return hits.stream().filter(k -> {
            AiDocument doc = k.getDocId() == null ? null : docById.get(k.getDocId());
            try {
                guard.requireDocReadable(doc);
                return true;
            } catch (BizException denied) {
                return false;
            }
        }).toList();
    }

    private Map<String, Object> row(Knowledge k) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", k.getId());
        m.put("docId", k.getDocId());
        m.put("docName", documentMetaCache.getFileName(k.getDocId()));
        m.put("title", k.getTitle());
        m.put("chunkIndex", k.getChunkIndex());
        m.put("status", k.getStatus());
        String content = k.getContent() == null ? "" : k.getContent().replaceAll("\\s+", " ").trim();
        m.put("snippet", content.length() > 80 ? content.substring(0, 80) + "…" : content);
        return m;
    }
}
