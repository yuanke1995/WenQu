package com.wenqu.ai.service.knowledge;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.KbFeedbackMapper;
import com.wenqu.ai.mapper.QaLogMapper;
import com.wenqu.ai.model.KbFeedback;
import com.wenqu.ai.model.QaLog;
import com.wenqu.ai.vo.kb.KbCoverageVo;
import com.wenqu.ai.vo.kb.KbTrendPointVo;
import com.wenqu.ai.vo.kb.KbUnmatchedVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 知识库洞察的问答日志聚合：近 N 天命中趋势、文档命中计数、未命中问题（含引用差评反馈）。
 * 从 {@link KbInsightsService} 的 insights 聚合中拆出，保持趋势/未命中这段统计逻辑独立可测。
 */
@Component
@RequiredArgsConstructor
public class KbInsightsTrendAggregator {

    private final QaLogMapper qaLogMapper;
    private final KbFeedbackMapper feedbackMapper;

    /** 近 N 天趋势、命中分布、未命中问题与覆盖率 */
    record TrendData(List<KbTrendPointVo> trendRows, Map<String, long[]> docHits,
                     List<KbUnmatchedVo> unmatchedVos, KbCoverageVo coverage) {
    }

    TrendData aggregate(String kbId, int d, LocalDateTime cutoff, Set<String> docIds) {
        List<QaLog> logs = loadLogs(cutoff);
        Map<String, long[]> trend = initTrend(d);
        Map<String, long[]> docHits = new HashMap<>();
        Map<String, Map<String, Object>> unmatched = new LinkedHashMap<>();
        LogAggregate aggregate = new LogAggregate(kbId, docIds, trend, docHits, unmatched);
        for (QaLog log : logs) {
            processLog(log, aggregate);
        }
        // 用户「引用没用」反馈并入未命中（对话侧反馈可能没有 question，用占位文案）
        for (KbFeedback f : loadBadFeedback(kbId, cutoff)) {
            processFeedback(f, unmatched);
        }
        return buildResult(trend, docHits, unmatched);
    }

    private List<QaLog> loadLogs(LocalDateTime cutoff) {
        return qaLogMapper.selectList(new LambdaQueryWrapper<QaLog>()
                .eq(QaLog::getRetrievalAttempted, 1)
                .ge(QaLog::getCreatedAt, cutoff)
                .select(QaLog::getQuestion, QaLog::getHitDocIds, QaLog::getKbIds, QaLog::getCreatedAt)
                .last("LIMIT 20000"));
    }

    private List<KbFeedback> loadBadFeedback(String kbId, LocalDateTime cutoff) {
        return feedbackMapper.selectList(new LambdaQueryWrapper<KbFeedback>()
                .eq(KbFeedback::getKbId, kbId)
                .eq(KbFeedback::getUseful, 0)
                .ge(KbFeedback::getCreateTime, cutoff)
                .last("LIMIT 500"));
    }

    private Map<String, long[]> initTrend(int d) {
        Map<String, long[]> trend = new LinkedHashMap<>();
        for (int i = d - 1; i >= 0; i--) {
            trend.put(LocalDate.now().minusDays(i).toString(), new long[2]);
        }
        return trend;
    }

    /** 聚合过程中的共享状态。 */
    private record LogAggregate(String kbId, Set<String> docIds, Map<String, long[]> trend,
                                Map<String, long[]> docHits, Map<String, Map<String, Object>> unmatched) {
    }

    private void processLog(QaLog log, LogAggregate aggregate) {
        if (log.getCreatedAt() == null){ return; }
        boolean any = recordDocHits(log, aggregate.docIds(), aggregate.docHits());
        // 库归属：本轮检索范围明确包含本库，才算本库的一次问答（命中/未命中都算）。
        // 存量日志没有库范围，只能靠命中反推——零命中无法归属任何库，不能算成本库的未命中，
        // 否则新建库会凭空继承其他库的历史未命中问题。
        if (!kbScopeContains(log.getKbIds(), aggregate.kbId()) && !any){ return; }
        recordTrend(log, aggregate.trend(), any);
        if (!any) {
            recordUnmatched(log, aggregate.unmatched());
        }
    }

    private boolean recordDocHits(QaLog log, Set<String> docIds, Map<String, long[]> docHits) {
        if (log.getHitDocIds() == null || log.getHitDocIds().isBlank()){ return false; }
        boolean any = false;
        for (String raw : log.getHitDocIds().split(",")) {
            String docId = raw.trim();
            if (!docId.isEmpty() && docIds.contains(docId)) {
                any = true;
                docHits.computeIfAbsent(docId, k -> new long[1])[0]++;
            }
        }
        return any;
    }

    private void recordTrend(QaLog log, Map<String, long[]> trend, boolean any) {
        long[] arr = trend.get(log.getCreatedAt().toLocalDate().toString());
        if (arr == null){ return; }
        if (any) {
            arr[0]++;
        } else {
            arr[1]++;
        }
    }

    private void recordUnmatched(QaLog log, Map<String, Map<String, Object>> unmatched) {
        String q = log.getQuestion() == null ? "" : log.getQuestion().trim();
        if (q.isEmpty()){ return; }
        String reason = log.getHitDocIds() == null || log.getHitDocIds().isBlank() ? "no_result" : "low";
        Map<String, Object> u = unmatched.computeIfAbsent(q, k -> {
            Map<String, Object> init = new LinkedHashMap<>();
            init.put("question", k);
            init.put("count", 0L);
            init.put("lastAt", log.getCreatedAt());
            init.put("reason", reason);
            return init;
        });
        u.put("count", lng(u.get("count")) + 1);
        LocalDateTime last = (LocalDateTime) u.get("lastAt");
        if (log.getCreatedAt().isAfter(last)){ u.put("lastAt", log.getCreatedAt()); }
    }

    private void processFeedback(KbFeedback f, Map<String, Map<String, Object>> unmatched) {
        String q = f.getQuestion() == null || f.getQuestion().isBlank()
                ? "（对话引用未记录问题）" : f.getQuestion().trim();
        String reason = f.getKnowledgeId() == null || f.getKnowledgeId().isBlank() ? "no_result" : "feedback";
        Map<String, Object> u = unmatched.computeIfAbsent(q, k -> {
            Map<String, Object> init = new LinkedHashMap<>();
            init.put("question", k);
            init.put("count", 0L);
            init.put("lastAt", f.getCreateTime());
            init.put("reason", reason);
            return init;
        });
        u.put("count", lng(u.get("count")) + 1);
        LocalDateTime last = (LocalDateTime) u.get("lastAt");
        if (f.getCreateTime() != null && (last == null || f.getCreateTime().isAfter(last))) {
            u.put("lastAt", f.getCreateTime());
        }
    }

    private TrendData buildResult(Map<String, long[]> trend, Map<String, long[]> docHits,
                                  Map<String, Map<String, Object>> unmatched) {
        long hitTotal = trend.values().stream().mapToLong(a -> a[0]).sum();
        long missTotal = trend.values().stream().mapToLong(a -> a[1]).sum();
        long total = hitTotal + missTotal;
        KbCoverageVo coverage = new KbCoverageVo(total, hitTotal,
                total == 0 ? 0 : Math.round(hitTotal * 1000.0 / total) / 10.0);
        List<KbTrendPointVo> trendRows = new ArrayList<>();
        trend.forEach((day, arr) -> trendRows.add(new KbTrendPointVo(day, arr[0], arr[1])));
        return new TrendData(trendRows, docHits, buildUnmatchedVos(unmatched), coverage);
    }

    private List<KbUnmatchedVo> buildUnmatchedVos(Map<String, Map<String, Object>> unmatched) {
        List<Map<String, Object>> rows = new ArrayList<>(unmatched.values());
        rows.sort(Comparator
                .comparingLong((Map<String, Object> x) -> lng(x.get("count"))).reversed()
                .thenComparing(x -> (LocalDateTime) x.get("lastAt"), Comparator.nullsLast(Comparator.reverseOrder())));
        if (rows.size() > 20){ rows = new ArrayList<>(rows.subList(0, 20)); }
        return rows.stream()
                .map(x -> new KbUnmatchedVo(
                        String.valueOf(x.get("question")),
                        lng(x.get("count")),
                        (LocalDateTime) x.get("lastAt"),
                        x.get("reason") == null ? null : String.valueOf(x.get("reason"))))
                .toList();
    }

    private static long lng(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    /** 问答日志里的库范围（逗号分隔）是否包含指定库；空范围=存量/未限定，返回 false。 */
    private static boolean kbScopeContains(String kbIds, String kbId) {
        if (kbIds == null || kbIds.isBlank() || kbId == null || kbId.isBlank()){ return false; }
        for (String id : kbIds.split(",")) {
            if (kbId.equals(id.trim())){ return true; }
        }
        return false;
    }
}
