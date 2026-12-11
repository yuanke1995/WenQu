package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.RetrievalEvalGovernanceMapper;
import com.wenqu.ai.mapper.RetrievalEvalResultMapper;
import com.wenqu.ai.mapper.RetrievalEvalRunMapper;
import com.wenqu.ai.model.RetrievalEvalCase;
import com.wenqu.ai.model.RetrievalEvalGovernance;
import com.wenqu.ai.model.RetrievalEvalResult;
import com.wenqu.ai.model.RetrievalEvalRun;
import com.wenqu.ai.model.RetrievalEvalSet;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 检索评估标签治理：按月扫描「失效 gold / 弱监督未确认 / 无答案误答」三类待处理项。
 *
 * <p>治理只做发现与留痕，不自动改标签——标签是评估尺子的刻度，自动改会把尺子本身改坏。
 * 扫描结果落 {@code c_ai_retrieval_eval_governance}，明细在 reportJson，前端按三类清单展示。</p>
 */
@Slf4j
@Service
public class RetrievalEvalGovernanceService {

    private final RetrievalEvalCatalogService catalog;
    private final RetrievalEvalRunMapper runMapper;
    private final RetrievalEvalResultMapper resultMapper;
    private final RetrievalEvalGovernanceMapper governanceMapper;

    public RetrievalEvalGovernanceService(RetrievalEvalCatalogService catalog,
                                          RetrievalEvalRunMapper runMapper,
                                          RetrievalEvalResultMapper resultMapper,
                                          RetrievalEvalGovernanceMapper governanceMapper) {
        this.catalog = catalog;
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.governanceMapper = governanceMapper;
    }

    /** 执行一次治理扫描并落库；scopeKbId 为空表示扫描全部评估集。 */
    public Map<String, Object> scan(String scopeKbId, String createdBy) {
        long start = System.currentTimeMillis();
        String scope = normalize(scopeKbId);
        RetrievalEvalGovernance row = new RetrievalEvalGovernance();
        row.setScopeKbId(scope);
        row.setCreatedBy(createdBy);
        row.setCreateTime(LocalDateTime.now());
        try {
            JSONObject report = buildReport(scope, start);
            int itemCount = report.getIntValue("itemCount");
            row.setStatus(itemCount == 0 && report.getIntValue("caseCount") == 0 ? "empty" : "done");
            row.setItemCount(itemCount);
            row.setStaleCount(report.getIntValue("staleCount"));
            row.setUnverifiedCount(report.getIntValue("unverifiedCount"));
            row.setFalseAnswerCount(report.getIntValue("falseAnswerCount"));
            row.setReportJson(report.toJSONString());
        } catch (Exception e) {
            log.error("[Eval] 标签治理扫描失败 scope={}", scope, e);
            row.setStatus("error");
            row.setItemCount(0);
            row.setStaleCount(0);
            row.setUnverifiedCount(0);
            row.setFalseAnswerCount(0);
            row.setReportJson(errorReport(scope, e).toJSONString());
        }
        governanceMapper.insert(row);
        log.info("[Eval] 标签治理扫描完成 scope={} status={} items={}", scope, row.getStatus(), row.getItemCount());
        return view(row);
    }

    /** 最近一次治理扫描；没有记录时返回 none 占位，前端不必区分 null。 */
    public Map<String, Object> latest(String scopeKbId) {
        String scope = normalize(scopeKbId);
        LambdaQueryWrapper<RetrievalEvalGovernance> qw = new LambdaQueryWrapper<>();
        if (scope == null) {
            qw.isNull(RetrievalEvalGovernance::getScopeKbId);
        } else {
            qw.eq(RetrievalEvalGovernance::getScopeKbId, scope);
        }
        qw.orderByDesc(RetrievalEvalGovernance::getCreateTime).last("LIMIT 1");
        RetrievalEvalGovernance row = governanceMapper.selectOne(qw);
        return row == null ? noneView(scope) : view(row);
    }

    // ==================== 扫描 ====================

    private JSONObject buildReport(String scope, long start) {
        List<RetrievalEvalSet> sets = activeSets(scope);
        JSONArray stale = new JSONArray();
        JSONArray unverified = new JSONArray();
        JSONArray falseAnswer = new JSONArray();
        JSONArray setRefs = new JSONArray();
        int caseCount = 0;
        int staleBlocks = 0;
        for (RetrievalEvalSet set : sets) {
            List<RetrievalEvalCase> cases = catalog.casesOf(set.getId(), null);
            RetrievalEvalRun latestRun = latestSuccessfulRun(set.getId());
            setRefs.add(setRef(set, latestRun, cases.size()));
            if (cases.isEmpty()) continue;
            caseCount += cases.size();
            staleBlocks += addStaleRows(stale, set, cases);
            addUnverifiedRows(unverified, set, cases);
            if (latestRun != null) addFalseAnswerRows(falseAnswer, set, latestRun, cases);
        }
        JSONObject report = new JSONObject();
        report.put("scopeKbId", scope);
        report.put("scannedAt", LocalDateTime.now().toString());
        report.put("durationMs", System.currentTimeMillis() - start);
        report.put("setCount", sets.size());
        report.put("caseCount", caseCount);
        report.put("staleCount", stale.size());
        report.put("staleBlockCount", staleBlocks);
        report.put("unverifiedCount", unverified.size());
        report.put("falseAnswerCount", falseAnswer.size());
        report.put("itemCount", stale.size() + unverified.size() + falseAnswer.size());
        report.put("sets", setRefs);
        report.put("stale", stale);
        report.put("unverified", unverified);
        report.put("falseAnswer", falseAnswer);
        report.put("note", "无答案误答使用检索证据代理：最近一次成功运行中，非 answerable 题仍返回检索块即列入复核。");
        return report;
    }

    /** 全部范围时取每个 scope 的最新评估集；指定范围时只取该库最新评估集。 */
    private List<RetrievalEvalSet> activeSets(String scope) {
        if (scope != null) {
            RetrievalEvalSet set = catalog.activeSet(scope);
            return set == null ? List.of() : List.of(set);
        }
        Map<String, RetrievalEvalSet> latestByScope = new LinkedHashMap<>();
        for (RetrievalEvalSet set : catalog.listSets()) {
            String key = set.getScopeKbId() == null ? "" : set.getScopeKbId();
            latestByScope.putIfAbsent(key, set);
        }
        return new ArrayList<>(latestByScope.values());
    }

    private int addStaleRows(JSONArray out, RetrievalEvalSet set, List<RetrievalEvalCase> cases) {
        Set<String> expected = new LinkedHashSet<>();
        for (RetrievalEvalCase c : cases) expected.addAll(catalog.parseIds(c.getExpectedKnowledgeIds()));
        Set<String> existing = catalog.loadExistingKnowledgeIds(expected);
        int blocks = 0;
        for (RetrievalEvalCase c : cases) {
            List<String> missing = new ArrayList<>();
            for (String id : catalog.parseIds(c.getExpectedKnowledgeIds())) {
                if (!existing.contains(id) && !missing.contains(id)) missing.add(id);
            }
            if (missing.isEmpty()) continue;
            Map<String, Object> row = baseRow(set, c);
            row.put("staleIds", missing);
            out.add(row);
            blocks += missing.size();
        }
        return blocks;
    }

    private void addUnverifiedRows(JSONArray out, RetrievalEvalSet set, List<RetrievalEvalCase> cases) {
        for (RetrievalEvalCase c : cases) {
            if (!enabled(c) || !needsReview(c)) continue;
            Map<String, Object> row = baseRow(set, c);
            row.put("source", c.getSource());
            row.put("note", c.getNote());
            row.put("humanVerified", c.getHumanVerified());
            out.add(row);
        }
    }

    private void addFalseAnswerRows(JSONArray out, RetrievalEvalSet set,
                                    RetrievalEvalRun run, List<RetrievalEvalCase> cases) {
        Map<String, RetrievalEvalCase> byId = new LinkedHashMap<>();
        for (RetrievalEvalCase c : cases) byId.put(c.getId(), c);
        String group = firstGroupName(run.getGroupsJson());
        LambdaQueryWrapper<RetrievalEvalResult> qw = new LambdaQueryWrapper<RetrievalEvalResult>()
                .eq(RetrievalEvalResult::getRunId, run.getId())
                .eq(group != null, RetrievalEvalResult::getGroupName, group);
        for (RetrievalEvalResult r : resultMapper.selectList(qw)) {
            if (!isFalseAnswerCandidate(r)) continue;
            RetrievalEvalCase c = byId.get(r.getCaseId());
            Map<String, Object> row = baseRow(set, c);
            row.put("caseId", r.getCaseId());
            row.put("question", c == null ? r.getQuestion() : c.getQuestion());
            row.put("answerability", normalizeAnswerability(r.getAnswerability()));
            row.put("expectedAction", r.getExpectedAction());
            row.put("evidenceCount", hitCount(r.getHitsJson()));
            row.put("firstRank", r.getFirstRank() == null ? 0 : r.getFirstRank());
            row.put("judgeCovered", r.getJudgeCovered());
            row.put("runId", run.getId());
            row.put("runStatus", run.getStatus());
            row.put("runTime", run.getCreateTime() == null ? null : run.getCreateTime().toString());
            out.add(row);
        }
    }

    /**
     * 无答案误答的检索侧代理：非 answerable 题仍有检索块（或首个期望块有排名）说明门没有拒答。
     * 精确口径需要落库 gateKept，当前逐题结果只存 hits/recall/firstRank，故先按证据存在判定。
     */
    static boolean isFalseAnswerCandidate(RetrievalEvalResult r) {
        if (r == null) return false;
        String type = normalizeAnswerability(r.getAnswerability());
        if ("answerable_in_scope".equals(type)) return false;
        int rank = r.getFirstRank() == null ? 0 : r.getFirstRank();
        return hitCount(r.getHitsJson()) > 0 || rank > 0;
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

    private RetrievalEvalRun latestSuccessfulRun(String setId) {
        List<RetrievalEvalRun> runs = runMapper.selectList(new LambdaQueryWrapper<RetrievalEvalRun>()
                .eq(RetrievalEvalRun::getSetId, setId)
                .in(RetrievalEvalRun::getStatus, List.of("succeeded", "partial"))
                .orderByDesc(RetrievalEvalRun::getCreateTime)
                .last("LIMIT 1"));
        return runs.isEmpty() ? null : runs.get(0);
    }

    private String firstGroupName(String groupsJson) {
        if (groupsJson == null || groupsJson.isBlank()) return null;
        try {
            JSONArray groups = JSON.parseArray(groupsJson);
            return groups == null || groups.isEmpty() ? null : groups.getJSONObject(0).getString("name");
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 展示 ====================

    private Map<String, Object> baseRow(RetrievalEvalSet set, RetrievalEvalCase c) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("setId", set.getId());
        row.put("setVersion", set.getVersion());
        row.put("scopeKbId", set.getScopeKbId());
        row.put("caseId", c == null ? null : c.getId());
        row.put("question", c == null ? null : c.getQuestion());
        row.put("enabled", c == null ? null : c.getEnabled());
        row.put("needsReview", c == null ? null : c.getNeedsReview());
        row.put("answerability", c == null ? null : normalizeAnswerability(c.getAnswerability()));
        row.put("caseSource", c == null ? null : c.getSource());
        return row;
    }

    private Map<String, Object> setRef(RetrievalEvalSet set, RetrievalEvalRun run, int caseCount) {
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("setId", set.getId());
        ref.put("setVersion", set.getVersion());
        ref.put("scopeKbId", set.getScopeKbId());
        ref.put("caseCount", caseCount);
        ref.put("runId", run == null ? null : run.getId());
        ref.put("runStatus", run == null ? null : run.getStatus());
        ref.put("runTime", run == null || run.getCreateTime() == null ? null : run.getCreateTime().toString());
        return ref;
    }

    private Map<String, Object> view(RetrievalEvalGovernance row) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", row.getId());
        out.put("scopeKbId", row.getScopeKbId());
        out.put("status", row.getStatus());
        out.put("itemCount", nvl(row.getItemCount()));
        out.put("staleCount", nvl(row.getStaleCount()));
        out.put("unverifiedCount", nvl(row.getUnverifiedCount()));
        out.put("falseAnswerCount", nvl(row.getFalseAnswerCount()));
        out.put("createdBy", row.getCreatedBy());
        out.put("createTime", row.getCreateTime());
        out.put("report", parseReport(row.getReportJson()));
        return out;
    }

    private Map<String, Object> noneView(String scope) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", null);
        out.put("scopeKbId", scope);
        out.put("status", "none");
        out.put("itemCount", 0);
        out.put("staleCount", 0);
        out.put("unverifiedCount", 0);
        out.put("falseAnswerCount", 0);
        out.put("createdBy", null);
        out.put("createTime", null);
        out.put("report", emptyReport(scope));
        return out;
    }

    private JSONObject emptyReport(String scope) {
        JSONObject report = new JSONObject();
        report.put("scopeKbId", scope);
        report.put("setCount", 0);
        report.put("caseCount", 0);
        report.put("itemCount", 0);
        report.put("stale", new JSONArray());
        report.put("unverified", new JSONArray());
        report.put("falseAnswer", new JSONArray());
        report.put("sets", new JSONArray());
        return report;
    }

    private JSONObject errorReport(String scope, Exception e) {
        JSONObject report = emptyReport(scope);
        report.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        report.put("scannedAt", LocalDateTime.now().toString());
        return report;
    }

    private Object parseReport(String json) {
        if (json == null || json.isBlank()) return new JSONObject();
        try {
            return JSON.parseObject(json);
        } catch (Exception e) {
            JSONObject out = new JSONObject();
            out.put("error", "治理报告解析失败");
            return out;
        }
    }

    private static int nvl(Integer v) {
        return v == null ? 0 : v;
    }

    private static boolean enabled(RetrievalEvalCase c) {
        return c.getEnabled() == null || c.getEnabled() != 0;
    }

    private static boolean needsReview(RetrievalEvalCase c) {
        return c.getNeedsReview() == null || c.getNeedsReview() != 0;
    }

    private static String normalizeAnswerability(String value) {
        return value == null || value.isBlank() ? "answerable_in_scope" : value;
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
