package com.wenqu.ai.service.kbapi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.dto.KbRetrievalRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.knowledge.KnowledgeBaseService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.quota.QuotaSubjectResolver;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;

/**
 * 知识库对外 API 只读：混合检索直通、知识库列表/详情、库内文档列表（含解析进度）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class KbApiQueryService {

    private static final int RETRIEVAL_TOP_K_MAX = 50;
    private static final int RETRIEVAL_TOP_K_DEFAULT = 20;

    private final KbApiAccessGuard guard;
    private final HybridRetrievalService hybridRetrievalService;
    private final KnowledgeBaseService kbService;
    private final DocumentService documentService;
    private final RateLimitService rateLimitService;

    public ResultJson retrieval(KbRetrievalRequest body) {
        guard.requireScope(ApiKeyService.SCOPE_KB_READ);
        String rateIdentity = QuotaSubjectResolver.rateIdentity();
        rateLimitService.checkRateLimit("retrieval", rateIdentity != null ? rateIdentity : RequestUser.uid());
        String query = requireQuery(body == null ? null : body.getQuery());
        List<String> kbIds = requestedKbIds(body == null ? null : body.getKnowledgeBaseIds());
        List<String> visibleKbIds = filterVisible(kbIds);
        if (!kbIds.isEmpty() && visibleKbIds.isEmpty()) {
            throw new BizException("指定的知识库均不存在或不可见");
        }
        int topK = clampTopK(body == null ? null : body.getTopK());
        HybridRetrievalService.RetrievalDiag diag = new HybridRetrievalService.RetrievalDiag();
        List<HybridRetrievalService.Hit> hits =
                hybridRetrievalService.search(query, diag, visibleKbIds.isEmpty() ? null : visibleKbIds, false);
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> chunks = buildChunks(hits, body == null ? null : body.getMinScore(), topK);
        out.put("chunks", chunks);
        out.put("total", chunks.size());
        List<String> warnings = warningsOf(diag);
        if (!warnings.isEmpty()) {
            out.put("warnings", warnings);
        }
        return ResultJson.ok(out);
    }

    private static String requireQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new BizException("query 不能为空");
        }
        if (query.length() > 8000) {
            throw new BizException("query 过长（上限 8000 字）");
        }
        return query;
    }

    private static List<String> requestedKbIds(List<String> raw) {
        List<String> kbIds = new ArrayList<>();
        if (raw != null) {
            for (String id : raw) {
                if (id != null && !id.isBlank()) {
                    kbIds.add(id.trim());
                }
            }
        }
        return kbIds;
    }

    private List<String> filterVisible(List<String> kbIds) {
        List<String> visible = new ArrayList<>();
        for (String id : kbIds) {
            KnowledgeBase kb = kbService.get(id);
            if (kb != null && guard.canReadKb(kb)) {
                visible.add(id);
            }
        }
        return visible;
    }

    private static int clampTopK(Integer topK) {
        int v = topK == null ? RETRIEVAL_TOP_K_DEFAULT : topK;
        return Math.max(1, Math.min(v, RETRIEVAL_TOP_K_MAX));
    }

    private static List<Map<String, Object>> buildChunks(List<HybridRetrievalService.Hit> hits,
                                                         Double minScore, int topK) {
        List<Map<String, Object>> chunks = new ArrayList<>();
        for (HybridRetrievalService.Hit h : hits) {
            if (minScore != null && h.score() < minScore) {
                continue;
            }
            if (chunks.size() >= topK) {
                break;
            }
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("id", h.knowledgeId());
            c.put("text", h.content());
            c.put("score", h.score());
            c.put("title", h.title());
            c.put("titlePath", h.titlePath());
            c.put("docId", h.docId());
            c.put("kbId", h.kbId());
            c.put("chunkIndex", h.chunkIndex());
            c.put("images", h.images() == null ? List.of() : h.images());
            chunks.add(c);
        }
        return chunks;
    }

    private static List<String> warningsOf(HybridRetrievalService.RetrievalDiag diag) {
        List<String> warnings = new ArrayList<>();
        if (diag.isVectorPartialFailed()) {
            warnings.add("向量检索部分失败，结果可能不完整");
        }
        if (diag.isKeywordFailed()) {
            warnings.add("关键词检索失败，仅向量结果");
        }
        if (diag.isKeywordFallback()) {
            warnings.add("关键词引擎降级为数据库匹配");
        }
        return warnings;
    }

    public ResultJson listKbs() {
        guard.requireScope(ApiKeyService.SCOPE_KB_READ);
        List<Map<String, Object>> all = kbService.listWithCounts().stream()
                .filter(m -> guard.canReadKb(m.builtin(), m.createdBy()))
                .map(KbApiViews::kbBrief)
                .toList();
        return ResultJson.ok(Map.of("knowledgeBases", all, "total", all.size()));
    }

    public ResultJson getKb(String id) {
        guard.requireScope(ApiKeyService.SCOPE_KB_READ);
        KnowledgeBase kb = mustReadable(id);
        if (kb == null) {
            throw new BizException(404, "知识库不存在");
        }
        return ResultJson.ok(KbApiViews.kbBrief(KbApiViews.toMap(kb)));
    }

    public ResultJson listDocs(String id) {
        guard.requireScope(ApiKeyService.SCOPE_KB_READ);
        KnowledgeBase kb = mustReadable(id);
        if (kb == null) {
            throw new BizException(404, "知识库不存在");
        }
        boolean builtin = Integer.valueOf(1).equals(kb.getBuiltin());
        List<Map<String, Object>> docs = documentService.list(id).stream()
                .filter(d -> (builtin && guard.isAdmin()) || guard.canReadDoc(d))
                .map(KbApiViews::docBrief)
                .toList();
        return ResultJson.ok(Map.of("documents", docs, "total", docs.size()));
    }

    private KnowledgeBase mustReadable(String id) {
        KnowledgeBase kb = kbService.get(id);
        if (kb == null) {
            return null;
        }
        return guard.canReadKb(kb) ? kb : null;
    }
}
