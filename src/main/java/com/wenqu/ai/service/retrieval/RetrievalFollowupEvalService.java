package com.wenqu.ai.service.retrieval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.mapper.MessageMapper;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.Message;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.CaseResult;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.EvalCase;
import com.wenqu.ai.service.eval.RetrievalEvaluationService.HitInfo;
import com.wenqu.ai.vo.eval.EvalFollowupCaseVo;
import com.wenqu.ai.vo.eval.EvalFollowupVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.wenqu.ai.service.eval.RetrievalEvalEngine;

/**
 * 追问改写评估：从指定会话回放「前文 + 用户问题」，对比改写开/关的检索指标。
 *
 * <p>从 {@link RetrievalEvaluationService} 拆出，保持用例构造与改写路由口径不变。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RetrievalFollowupEvalService {

    private final MessageMapper messageMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final FollowUpQueryRewriter queryRewriter;
    private final RetrievalEvalEngine engine;
    private final HybridRetrievalService retrievalService;

    private record FollowupCaseData(EvalCase evalCase, List<Map<String, Object>> prefix) {
    }

    private record FollowupCaseOutcome(CaseResult baseline, CaseResult rewritten,
                                       EvalFollowupCaseVo detail, boolean applied, long elapsedMs) {
    }

    /**
     * 追问改写评估：从指定会话回放「前文 + 用户问题」，同一批用例对比改写开/关的 recall/MRR。
     *
     * <p>用例构造与检索评估同口径：用户问题的期望资料取该轮回答的引用来源（知识块 id），
     * 只保留仍存活的块；前缀取该问题之前的最近 6 条消息（没有前文的轮次不算追问）。
     * <p>改写路由：`rewrite(question)` 成功 → `searchMulti([改写词, 原词])` + 用改写词重排；
     * 未改写（含超时/失败）→ 与基线同一份结果，保证对比只反映「改写是否带来增量」。
     */
    public EvalFollowupVo runFollowUpEval(String sessionId, int maxCases, String modelRef, String uid) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new com.wenqu.ai.common.BizException("请指定要评估的会话");
        }
        int cap = Math.max(1, Math.min(maxCases <= 0 ? 8 : maxCases, 20));
        List<Message> rows = messageMapper.selectList(new LambdaQueryWrapper<Message>()
                .eq(Message::getSessionId, sessionId)
                .orderByAsc(Message::getSequence));
        List<FollowupCaseData> data = buildCases(rows, cap);
        List<EvalCase> cases = data.stream().map(FollowupCaseData::evalCase).toList();
        List<Integer> ks = List.of(5);
        List<CaseResult> baseline = new ArrayList<>();
        List<CaseResult> rewritten = new ArrayList<>();
        List<EvalFollowupCaseVo> detail = new ArrayList<>();
        int appliedCount = 0;
        long rewriteMsTotal = 0;
        for (FollowupCaseData item : data) {
            FollowupCaseOutcome outcome = evaluateCase(item, modelRef, sessionId, uid, ks);
            baseline.add(outcome.baseline());
            rewritten.add(outcome.rewritten());
            detail.add(outcome.detail());
            if (outcome.applied()) {
                appliedCount++;
                rewriteMsTotal += outcome.elapsedMs();
            }
        }
        Map<String, Double> bm = engine.computeMetrics(cases, baseline, ks);
        Map<String, Double> rm = engine.computeMetrics(cases, rewritten, ks);
        long avgRewriteMs = appliedCount == 0 ? 0 : rewriteMsTotal / appliedCount;
        log.info("[Eval] 追问改写评估: session={} 用例 {} 改写 {} 基线 recall@5={} 改写 recall@5={}",
                sessionId, cases.size(), appliedCount, bm.get("recall@5"), rm.get("recall@5"));
        return new EvalFollowupVo(sessionId, cases.size(), appliedCount, avgRewriteMs, bm, rm,
                rm.getOrDefault("recall@5", 0.0) - bm.getOrDefault("recall@5", 0.0), detail);
    }

    private List<FollowupCaseData> buildCases(List<Message> rows, int cap) {
        List<FollowupCaseData> data = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Map<String, List<Map<String, Object>>> prefixes = new LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            EvalCase c = buildCaseForRow(rows, i, seen, prefixes);
            if (c == null){ continue; }
            data.add(new FollowupCaseData(c, prefixes.get(c.id())));
        }
        if (data.size() > cap) {
            data = new ArrayList<>(data.subList(data.size() - cap, data.size()));
        }
        return data;
    }

    private EvalCase buildCaseForRow(List<Message> rows, int i, Set<String> seen,
                                     Map<String, List<Map<String, Object>>> prefixes) {
        Message a = rows.get(i);
        if (!"assistant".equals(a.getRole()) || a.getSources() == null || a.getSources().isBlank()){
            return null;
        }
        int ui = precedingUserIndex(rows, i);
        if (ui < 0){ return null; }
        Message q = rows.get(ui);
        if (q.getContent() == null || q.getContent().isBlank()){ return null; }
        String question = q.getContent().trim();
        if (!seen.add(question)){ return null; }
        List<String> valid = validKnowledgeIds(a.getSources());
        if (valid.isEmpty()){ return null; }
        List<Map<String, Object>> prefix = prefixOf(rows, ui);
        if (prefix.isEmpty()){ return null; }
        EvalCase c = new EvalCase("fu-" + i, question, valid, "followup");
        prefixes.put(c.id(), prefix);
        return c;
    }

    private static int precedingUserIndex(List<Message> rows, int i) {
        for (int j = i - 1; j >= 0; j--) {
            if ("user".equals(rows.get(j).getRole())) {
                return j;
            }
        }
        return -1;
    }

    private List<String> validKnowledgeIds(String sourcesJson) {
        List<String> ids = extractSourceIds(sourcesJson);
        if (ids.isEmpty()){ return List.of(); }
        Set<String> alive = new HashSet<>();
        for (Knowledge k : knowledgeMapper.selectBatchIds(ids)){ alive.add(String.valueOf(k.getId())); }
        return ids.stream().filter(alive::contains).distinct().toList();
    }

    private static List<Map<String, Object>> prefixOf(List<Message> rows, int ui) {
        List<Map<String, Object>> prefix = new ArrayList<>();
        for (int j = Math.max(0, ui - 6); j < ui; j++) {
            Message m = rows.get(j);
            if (m.getContent() == null || m.getContent().isBlank()){ continue; }
            if (!"user".equals(m.getRole()) && !"assistant".equals(m.getRole())){ continue; }
            prefix.add(Map.of("role", m.getRole(), "content", m.getContent()));
        }
        return prefix;
    }

    private FollowupCaseOutcome evaluateCase(FollowupCaseData item, String modelRef, String sessionId,
                                             String uid, List<Integer> ks) {
        EvalCase c = item.evalCase();
        List<HitInfo> baseHits = engine.searchHits(c.question(), "normal", null);
        CaseResult br = engine.computeCase(c, baseHits, ks);
        FollowUpQueryRewriter.Result r = queryRewriter.rewrite(new FollowUpQueryRewriter.RewriteRequest(
                modelRef, c.question(), c.question(), item.prefix(), uid, sessionId));
        boolean applied = r.applied();
        List<HitInfo> rwHits = baseHits;
        if (applied) {
            rwHits = engine.rerankForEval(
                    retrievalService.searchMulti(List.of(r.query(), c.question()), null, null), c.question());
        }
        CaseResult rr = engine.computeCase(c, rwHits, ks);
        EvalFollowupCaseVo vo = new EvalFollowupCaseVo(
                c.question(),
                c.expectedKnowledgeIds().size(),
                applied,
                applied ? r.query() : null,
                r.skipReason(),
                br.recallAtK().get("recall@5"),
                rr.recallAtK().get("recall@5"));
        return new FollowupCaseOutcome(br, rr, vo, applied, r.elapsedMs());
    }

    /** 引用来源 JSON → 知识块 id（与评估集生成同一口径） */
    private static List<String> extractSourceIds(String sourcesJson) {
        List<String> ids = new ArrayList<>();
        try {
            var arr = com.alibaba.fastjson2.JSON.parseArray(sourcesJson);
            for (int i = 0; i < arr.size(); i++) {
                var o = arr.getJSONObject(i);
                String id = o == null ? null : o.getString("knowledgeId");
                if (id != null && !id.isBlank()){ ids.add(id); }
            }
        } catch (Exception e) {
            log.debug("[Eval] 引用来源解析失败: {}", e.getMessage());
        }
        return ids;
    }
}
