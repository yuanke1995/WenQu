package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.RetrievalEvalResultMapper;
import com.wenqu.ai.mapper.RetrievalEvalRunMapper;
import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.model.RetrievalEvalResult;
import com.wenqu.ai.model.RetrievalEvalRun;
import com.wenqu.ai.model.RetrievalEvalSet;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 检索评估 P3-6：把一次运行里的失败样本纳入回归集。
 *
 * <p>「回归用例」不是重复题：目标评估集已有同问题时只补「回归」标签，缺失时按运行快照新建。
 * 失败口径与标签治理一致——有答案题 recall@5 &lt; 0.5；无答案/越界/权限/前提错误题仍有检索证据即误答。</p>
 */
@Slf4j
@Service
public class RetrievalEvalRegressionService {

    private static final int MAX_ITEMS = 200;

    private final RetrievalEvalCatalogService catalog;
    private final RetrievalEvalRunMapper runMapper;
    private final RetrievalEvalResultMapper resultMapper;

    public RetrievalEvalRegressionService(RetrievalEvalCatalogService catalog,
                                          RetrievalEvalRunMapper runMapper,
                                          RetrievalEvalResultMapper resultMapper) {
        this.catalog = catalog;
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
    }

    /** 预览：只算会新建/打标/已存在/需修复的数量，不落库。 */
    public Map<String, Object> preview(JSONObject body) {
        return build(body, false);
    }

    /** 执行：把可处理的失败样本纳入回归集。 */
    public Map<String, Object> create(JSONObject body) {
        return build(body, true);
    }

    private Map<String, Object> build(JSONObject body, boolean apply) {
        Context ctx = loadContext(body);
        Scan scan = scan(ctx, caseIds(body));
        Applied applied = apply ? persistAll(ctx, scan.items()) : countOnly(scan.items());
        return summary(ctx, scan, applied, apply);
    }

    private Context loadContext(JSONObject body) {
        String runId = requireRunId(body);
        RetrievalEvalRun run = requireRun(runId);
        String group = resolveGroup(run, body.getString("group"));
        String scope = normalizeScope(run.getScopeKbId());
        RetrievalEvalSet target = catalog.activeSet(scope);
        return new Context(runId, group, scope, target, casesByQuestion(target));
    }

    private static String requireRunId(JSONObject body) {
        String runId = body == null ? null : body.getString("runId");
        if (runId == null || runId.isBlank()) throw new BizException(400, "runId 不能为空");
        return runId;
    }

    private RetrievalEvalRun requireRun(String runId) {
        RetrievalEvalRun run = runMapper.selectById(runId);
        if (run == null) throw new BizException(404, "运行不存在");
        return run;
    }

    private Scan scan(Context ctx, List<String> requested) {
        List<RetrievalEvalResult> rows = resultMapper.selectList(new LambdaQueryWrapper<RetrievalEvalResult>()
                .eq(RetrievalEvalResult::getRunId, ctx.runId())
                .eq(ctx.group() != null, RetrievalEvalResult::getGroupName, ctx.group())
                .orderByAsc(RetrievalEvalResult::getCreateTime));
        if (rows.isEmpty()) throw new BizException("该运行还没有逐题结果，无法回流失败样本");
        List<Candidate> items = new ArrayList<>();
        for (RetrievalEvalResult row : rows) {
            if (!include(row, requested)) continue;
            Candidate candidate = candidate(row, ctx.byQuestion());
            if (candidate == null) continue;
            if (items.size() >= MAX_ITEMS) return new Scan(items, true);
            items.add(candidate);
        }
        return new Scan(items, false);
    }

    private static boolean include(RetrievalEvalResult row, List<String> requested) {
        return requested.isEmpty() || requested.contains(row.getCaseId());
    }

    private Candidate candidate(RetrievalEvalResult row, Map<String, RetrievalEvalCase> byQuestion) {
        String kind = failureKind(row);
        if (kind == null) return null;
        String question = questionOf(row);
        if (question.isEmpty()) return null;
        String type = typeOf(row.getAnswerability());
        Labels labels = labelsOf(row);
        RetrievalEvalCase existing = byQuestion.get(question);
        String status = statusOf(type, labels.hasGold(), existing);
        String warning = warningOf(type, labels, status);
        String note = noteOf(row, kind, warning);
        return new Candidate(row, question, type, expectedActionOf(row, type), kind, recall5(row),
                hitCount(row.getHitsJson()), labels.expected().size(), labels.expected(),
                labels.qrels() == null ? "[]" : labels.qrels().toJSONString(), status, warning,
                existing == null ? null : existing.getId(), note);
    }

    private Labels labelsOf(RetrievalEvalResult row) {
        List<String> rawExpected = catalog.parseIds(row.getExpectedIds());
        JSONArray rawQrels = parseQrels(row.getQrelsJson());
        Set<String> live = catalog.loadExistingKnowledgeIds(idsOf(rawExpected, rawQrels));
        List<String> expected = rawExpected.stream().filter(live::contains).distinct().toList();
        JSONArray qrels = filterQrels(rawQrels, live);
        return new Labels(expected, qrels, hasGold(qrels, expected), staleWarning(rawExpected, expected));
    }

    private static Set<String> idsOf(List<String> expected, JSONArray qrels) {
        Set<String> ids = new LinkedHashSet<>(expected);
        if (qrels == null) return ids;
        for (int i = 0; i < qrels.size(); i++) {
            JSONObject qrel = qrels.getJSONObject(i);
            if (qrel != null && qrel.getString("knowledgeId") != null) ids.add(qrel.getString("knowledgeId"));
        }
        return ids;
    }

    private static String staleWarning(List<String> rawExpected, List<String> expected) {
        int missing = rawExpected.size() - expected.size();
        return missing > 0 ? "已有 " + missing + " 个期望块失效" : null;
    }

    private String statusOf(String type, boolean hasGold, RetrievalEvalCase existing) {
        if (needsGold(type) && !hasGold) return "blocked";
        if (forbidsGold(type) && hasGold) return "blocked";
        if (existing == null) return "create";
        return isRegressionCase(existing) ? "tagged" : "tag";
    }

    private static String warningOf(String type, Labels labels, String status) {
        if (!"blocked".equals(status)) return labels.warning();
        return needsGold(type) ? "期望块已失效，需先人工重新标注" : "原用例标签与题目类型冲突，需先修复";
    }

    private static boolean needsGold(String type) {
        return "answerable_in_scope".equals(type);
    }

    private static boolean forbidsGold(String type) {
        return "unanswerable_in_scope".equals(type) || "out_of_scope".equals(type);
    }

    private boolean isRegressionCase(RetrievalEvalCase c) {
        return catalog.parseIds(c.getTags())
                .contains(RetrievalEvalCatalogService.REGRESSION_TAG);
    }

    private Applied persistAll(Context ctx, List<Candidate> candidates) {
        Counts counts = new Counts();
        Map<String, String> statuses = new LinkedHashMap<>();
        for (Candidate c : candidates) {
            String status = persist(ctx.scope(), c);
            counts.add(status);
            statuses.put(c.row().getCaseId(), status);
        }
        return new Applied(counts, statuses);
    }

    private String persist(String scope, Candidate c) {
        if (!processable(c.status())) return c.status();
        Map<String, Object> saved = catalog.appendRegressionCase(scope,
                new RetrievalEvalCatalogService.RegressionCaseDraft(
                        c.question(), c.expectedIds(), c.answerability(), c.expectedAction(),
                        c.qrelsJson(), c.note()));
        return savedStatus(saved);
    }

    private static boolean processable(String status) {
        return "create".equals(status) || "tag".equals(status);
    }

    private static String savedStatus(Map<String, Object> saved) {
        if (Boolean.TRUE.equals(saved.get("added"))) return "created";
        if (Boolean.TRUE.equals(saved.get("tagged"))) return "taggedNow";
        return "alreadyTagged";
    }

    private static Applied countOnly(List<Candidate> candidates) {
        Counts counts = new Counts();
        for (Candidate c : candidates) counts.add(c.status());
        return new Applied(counts, Map.of());
    }

    private Map<String, Object> summary(Context ctx, Scan scan, Applied applied, boolean apply) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", ctx.runId());
        out.put("group", ctx.group());
        out.put("scopeKbId", ctx.scope());
        out.put("setId", ctx.target() == null ? null : ctx.target().getId());
        out.put("setVersion", ctx.target() == null ? null : ctx.target().getVersion());
        out.put("failureCount", scan.items().size());
        out.put("created", applied.counts().created);
        out.put("tagged", applied.counts().tagged);
        out.put("alreadyTagged", applied.counts().alreadyTagged);
        out.put("blocked", applied.counts().blocked);
        out.put("truncated", scan.truncated());
        out.put("items", scan.items().stream()
                .map(c -> view(c, applied.statuses().get(c.row().getCaseId()))).toList());
        if (apply) {
            log.info("[Eval] 失败样本回流 run={} group={} scope={} created={} tagged={} already={} blocked={}",
                    ctx.runId(), ctx.group(), ctx.scope(), applied.counts().created,
                    applied.counts().tagged, applied.counts().alreadyTagged, applied.counts().blocked);
        }
        return out;
    }

    private static Map<String, Object> view(Candidate c, String appliedStatus) {
        String status = appliedStatus == null ? c.status() : appliedStatus;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("caseId", c.row().getCaseId());
        m.put("question", c.question());
        m.put("answerability", c.answerability());
        m.put("expectedAction", c.expectedAction());
        m.put("failureKind", c.kind());
        m.put("recall5", c.recall5());
        m.put("hitCount", c.hitCount());
        m.put("expectedCount", c.expectedCount());
        m.put("status", status);
        m.put("warning", c.warning());
        m.put("existingCaseId", c.existingCaseId());
        m.put("selectable", processable(status));
        return m;
    }

    /**
     * 与治理页签一致：执行失败不是标签失败；有答案题 recall@5 &lt; 0.5 才算；
     * 非有答案题只要有检索证据（hits 或 firstRank）就算误答候选。
     */
    static String failureKind(RetrievalEvalResult r) {
        if (r == null || (r.getError() != null && !r.getError().isBlank())) return null;
        String type = typeOf(r.getAnswerability());
        if ("answerable_in_scope".equals(type)) {
            Double recall = recall5(r);
            if (recall == null || recall >= 0.5) return null;
            return rankOf(r) > 0 ? "low" : "miss";
        }
        return hitCount(r.getHitsJson()) > 0 || rankOf(r) > 0 ? "false_answer" : null;
    }

    static Double recall5(RetrievalEvalResult r) {
        if (r == null || r.getRecallJson() == null || r.getRecallJson().isBlank()) return null;
        try {
            JSONObject recall = JSON.parseObject(r.getRecallJson());
            return recall == null ? null : recall.getDouble("recall@5");
        } catch (Exception e) {
            return null;
        }
    }

    static int hitCount(String hitsJson) {
        if (hitsJson == null || hitsJson.isBlank()) return 0;
        try {
            JSONArray arr = JSON.parseArray(hitsJson);
            return arr == null ? 0 : arr.size();
        } catch (Exception e) {
            return 0;
        }
    }

    static String typeOf(String value) {
        try {
            return RetrievalEvalGoldenValidator.normalizeAnswerability(value);
        } catch (BizException e) {
            return "answerable_in_scope";
        }
    }

    private static int rankOf(RetrievalEvalResult r) {
        return r.getFirstRank() == null ? 0 : r.getFirstRank();
    }

    private static String expectedActionOf(RetrievalEvalResult row, String type) {
        try {
            return RetrievalEvalGoldenValidator.normalizeAction(type, row.getExpectedAction());
        } catch (BizException e) {
            return defaultAction(type);
        }
    }

    private static String defaultAction(String type) {
        try {
            return RetrievalEvalGoldenValidator.normalizeAction(type, null);
        } catch (BizException e) {
            return "answer";
        }
    }

    private static boolean hasGold(JSONArray qrels, List<String> expected) {
        if (explicitGold(qrels)) return true;
        return (qrels == null || qrels.isEmpty()) && !expected.isEmpty();
    }

    private static boolean explicitGold(JSONArray qrels) {
        if (qrels == null) return false;
        for (int i = 0; i < qrels.size(); i++) {
            JSONObject qrel = qrels.getJSONObject(i);
            if (qrel != null && "gold".equals(qrel.getString("role"))) return true;
        }
        return false;
    }

    private static JSONArray filterQrels(JSONArray qrels, Set<String> live) {
        if (qrels == null) return null;
        JSONArray out = new JSONArray();
        for (int i = 0; i < qrels.size(); i++) {
            JSONObject qrel = qrels.getJSONObject(i);
            if (qrel != null && live.contains(qrel.getString("knowledgeId"))) out.add(qrel);
        }
        return out;
    }

    private static JSONArray parseQrels(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return JSON.parseArray(json);
        } catch (Exception e) {
            return null;
        }
    }

    private static String questionOf(RetrievalEvalResult row) {
        return row.getQuestion() == null ? "" : row.getQuestion().trim();
    }

    private static String noteOf(RetrievalEvalResult row, String kind, String warning) {
        String note = "失败样本回流：运行 " + shortId(row.getRunId()) + " / " + kindText(kind);
        return warning == null ? note : note + "；" + warning;
    }

    private static String resolveGroup(RetrievalEvalRun run, String requested) {
        if (requested != null && !requested.isBlank()) return requested.trim();
        try {
            JSONArray groups = JSON.parseArray(run.getGroupsJson());
            if (groups != null && !groups.isEmpty()) {
                return groups.getJSONObject(0).getString("name");
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String normalizeScope(String scope) {
        return scope == null || scope.isBlank() ? null : scope.trim();
    }

    private Map<String, RetrievalEvalCase> casesByQuestion(RetrievalEvalSet set) {
        Map<String, RetrievalEvalCase> out = new LinkedHashMap<>();
        if (set == null) return out;
        for (RetrievalEvalCase c : catalog.casesOf(set.getId(), null)) out.put(c.getQuestion(), c);
        return out;
    }

    private static List<String> caseIds(JSONObject body) {
        if (body == null || !(body.get("caseIds") instanceof List<?> list)) return List.of();
        return list.stream().map(String::valueOf).toList();
    }

    private static String shortId(String id) {
        if (id == null) return "—";
        return id.length() > 8 ? id.substring(0, 8) : id;
    }

    private static String kindText(String kind) {
        return switch (kind) {
            case "miss" -> "完全落空";
            case "low" -> "部分命中";
            case "false_answer" -> "无答案误答";
            default -> kind;
        };
    }

    private record Context(String runId, String group, String scope, RetrievalEvalSet target,
                           Map<String, RetrievalEvalCase> byQuestion) {
    }

    private record Scan(List<Candidate> items, boolean truncated) {
    }

    private record Labels(List<String> expected, JSONArray qrels, boolean hasGold, String warning) {
    }

    private record Candidate(RetrievalEvalResult row, String question, String answerability,
                             String expectedAction, String kind, Double recall5, int hitCount,
                             int expectedCount, List<String> expectedIds, String qrelsJson,
                             String status, String warning, String existingCaseId, String note) {
    }

    private record Applied(Counts counts, Map<String, String> statuses) {
    }

    private static final class Counts {
        private int created;
        private int tagged;
        private int alreadyTagged;
        private int blocked;

        private void add(String status) {
            switch (status) {
                case "create", "created" -> created++;
                case "tag", "taggedNow" -> tagged++;
                case "tagged", "alreadyTagged" -> alreadyTagged++;
                case "blocked" -> blocked++;
                default -> { }
            }
        }
    }
}
