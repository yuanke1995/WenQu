package com.wenqu.ai.service.eval;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.RetrievalEvalRunMapper;
import com.wenqu.ai.mapper.RetrievalEvalSetMapper;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.RetrievalEvalRun;
import com.wenqu.ai.model.RetrievalEvalSet;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.eval.EvalGateInput;
import com.wenqu.ai.vo.eval.GateCheckValue;
import com.wenqu.ai.vo.eval.GateConfig;
import com.wenqu.ai.vo.eval.GateMetricAssert;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 检索评估阈值门禁（P3-3）。
 *
 * <p>门禁只对<b>单库黄金集</b>生效：样本 ≥30 条且人工确认率 ≥80% 时，核心指标退化超过阈值判
 * {@code blocked}；样本不足时同一退化只判 {@code warn}，避免用不可信的小样本阻断业务。
 * 门禁结果落运行档案并通知管理员，阻断可通过填写原因人工豁免。</p>
 *
 * <p>本服务不写线上参数：参数灰度应用已退役，门禁只做质量判定与留痕。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RetrievalEvalGateService {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final double EPS = 1e-9;

    private final RetrievalEvalRunMapper runMapper;
    private final RetrievalEvalSetMapper setMapper;
    private final RetrievalEvalCatalogService catalog;
    private final ConfigService configService;
    private final NotificationService notificationService;
    private final KnowledgeBaseMapper knowledgeBaseMapper;

    /** 门禁阈值：样本下限、人工确认率下限、指标退化阈值（绝对值，0~1）。 */
    public GateConfig config() {
        int minCases = Math.max(1, configService.getInt("eval.gateMinCases", 30));
        double minVerified = clamp(configService.getDouble("eval.gateMinVerifiedPct", 80.0), 0, 100);
        double threshold = clamp(configService.getDouble("eval.gateThreshold", 0.05), 0.001, 1);
        return new GateConfig(minCases, minVerified, threshold);
    }

    /** 运行收口后调用：计算并落库门禁；已豁免的运行不再重算。 */
    public Map<String, Object> evaluateAndStore(RetrievalEvalRun run) {
        if (run == null || !"succeeded".equals(run.getStatus()) && !"partial".equals(run.getStatus())){ return null; }
        if ("exempted".equals(run.getGateStatus())){ return gateOf(run); }
        try {
            RetrievalEvalSet set = setMapper.selectById(run.getSetId());
            if (set == null){ return null; }
            RetrievalEvalRun baseline = baselineOf(run);
            GateConfig cfg = config();
            var detail = catalog.detail(set, false);
            int caseCount = detail.caseCount();
            int verifiedCount = detail.verifiedCount();
            Map<String, Object> gate = evaluate(new EvalGateInput(
                    parseMetrics(run.getMetricsJson()),
                    baseline == null ? Map.of() : parseMetrics(baseline.getMetricsJson()),
                    firstLayers(run.getGroupsJson()),
                    baseline == null ? Map.of() : firstLayers(baseline.getGroupsJson()),
                    caseCount, verifiedCount, run.getScopeKbId(),
                    baseline == null ? null : baseline.getId(), cfg));
            run.setGateStatus(String.valueOf(gate.get("status")));
            run.setGateJson(JSON.toJSONString(gate));
            runMapper.updateById(run);
            if ("blocked".equals(gate.get("status"))){ notifyBlocked(set, run, gate); }
            return gate;
        } catch (Exception e) {
            log.warn("[Eval] 门禁判定失败（不影响运行收口） run={}: {}", run.getId(), e.getMessage());
            return null;
        }
    }

    /** 人工豁免：只允许对 blocked 运行提交，必须写原因；留痕后状态改为 exempted。 */
    public Map<String, Object> exempt(String runId, String reason) {
        RetrievalEvalRun run = runMapper.selectById(runId);
        if (run == null){ throw new BizException(404, "运行不存在"); }
        if (!"blocked".equals(run.getGateStatus())) {
            throw new BizException(409, "只有被门禁阻断的运行才需要人工豁免");
        }
        String text = reason == null ? "" : reason.trim();
        if (text.length() < 4){ throw new BizException("请填写至少 4 个字的豁免原因"); }
        if (text.length() > 500){ text = text.substring(0, 500); }
        String uid = RequestUser.uid();
        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> gate = gateOf(run);
        if (gate == null){ gate = new LinkedHashMap<>(); }
        Map<String, Object> exemption = new LinkedHashMap<>();
        exemption.put("by", uid);
        exemption.put("reason", text);
        exemption.put("at", TIME_FMT.format(now));
        gate.put("status", "exempted");
        gate.put("exemption", exemption);
        gate.put("summary", "已人工豁免：" + text);
        run.setGateStatus("exempted");
        run.setGateJson(JSON.toJSONString(gate));
        run.setGateExemptBy(uid);
        run.setGateExemptReason(text);
        run.setGateExemptAt(now);
        runMapper.updateById(run);
        log.info("[Eval] 门禁人工豁免 run={} by={} reason={}", runId, uid, text);
        return gate;
    }

    public Map<String, Object> gateOf(RetrievalEvalRun run) {
        if (run == null || run.getGateJson() == null || run.getGateJson().isBlank()){ return null; }
        try {
            return JSON.parseObject(run.getGateJson());
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 判定口径（纯函数，单测直接覆盖） ====================

    static Map<String, Object> evaluate(EvalGateInput input) {
        Map<String, Double> current = input.current();
        Map<String, Double> baseline = input.baseline();
        Map<String, Object> currentLayers = input.currentLayers();
        Map<String, Object> baselineLayers = input.baselineLayers();
        int caseCount = input.caseCount();
        int verifiedCount = input.verifiedCount();
        String scopeKbId = input.scopeKbId();
        String baselineRunId = input.baselineRunId();
        GateConfig cfg = input.cfg();
        List<Map<String, Object>> checks = new ArrayList<>();
        addDropCheck(checks, new GateMetricAssert("recall@5", "recall@5", cfg.threshold()), current, baseline);
        addDropCheck(checks, new GateMetricAssert("nDCG@10", "nDCG@10", cfg.threshold()), current, baseline);
        addRiseCheck(checks, new GateMetricAssert("falseAnswerRate", "无答案误答率", cfg.threshold()),
                layerMetric(currentLayers, "abstention", "falseAnswerRate"),
                layerMetric(baselineLayers, "abstention", "falseAnswerRate"));
        List<Map<String, Object>> breaches = checks.stream()
                .filter(c -> Boolean.TRUE.equals(c.get("breach"))).toList();
        double verifiedRate = caseCount <= 0 ? 0 : (double) verifiedCount / caseCount;
        boolean eligible = scopeKbId != null && !scopeKbId.isBlank()
                && caseCount >= cfg.minCases()
                && verifiedRate + EPS >= cfg.minVerifiedPct() / 100.0;

        String status;
        String summary;
        if (baselineRunId == null) {
            status = "insufficient";
            summary = "首次同口径运行，暂无基线，门禁暂不判定";
        } else if (scopeKbId == null || scopeKbId.isBlank()) {
            status = breaches.isEmpty() ? "insufficient" : "warn";
            summary = "全库探索运行不进入正式门禁；请用单库黄金集评估";
        } else if (breaches.isEmpty()) {
            status = eligible ? "pass" : "insufficient";
            summary = eligible ? "核心指标未超过退化阈值"
                    : "样本不足，门禁尚未启用（需 ≥" + cfg.minCases() + " 条且确认率 ≥"
                    + Math.round(cfg.minVerifiedPct()) + "%）";
        } else if (eligible) {
            status = "blocked";
            summary = "门禁阻断：" + joinBreaches(breaches);
        } else {
            status = "warn";
            summary = "指标退化但样本不足，仅告警：" + joinBreaches(breaches);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", status);
        out.put("eligible", eligible);
        out.put("summary", summary);
        out.put("evaluatedAt", TIME_FMT.format(LocalDateTime.now()));
        out.put("baselineRunId", baselineRunId);
        out.put("caseCount", caseCount);
        out.put("verifiedCount", verifiedCount);
        out.put("verifiedRate", Math.round(verifiedRate * 1000) / 1000.0);
        Map<String, Object> conf = new LinkedHashMap<>();
        conf.put("minCases", cfg.minCases());
        conf.put("minVerifiedPct", cfg.minVerifiedPct());
        conf.put("threshold", cfg.threshold());
        out.put("config", conf);
        out.put("checks", checks);
        return out;
    }

    private static void addDropCheck(List<Map<String, Object>> checks, GateMetricAssert m,
                                     Map<String, Double> current, Map<String, Double> baseline) {
        Double cur = current.get(m.key());
        Double base = baseline.get(m.key());
        if (cur == null || base == null){ return; }
        double delta = cur - base;
        checks.add(check(new GateCheckValue(m.key(), m.label(), cur, base, delta,
                m.threshold(), delta < -m.threshold() - EPS)));
    }

    private static void addRiseCheck(List<Map<String, Object>> checks, GateMetricAssert m,
                                     Double current, Double baseline) {
        if (current == null || baseline == null){ return; }
        double delta = current - baseline;
        checks.add(check(new GateCheckValue(m.key(), m.label(), current, baseline, delta, m.threshold(),
                delta > m.threshold() + EPS)));
    }

    private static Map<String, Object> check(GateCheckValue v) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("key", v.key());
        c.put("label", v.label());
        c.put("current", round3(v.current()));
        c.put("baseline", round3(v.baseline()));
        c.put("delta", round3(v.delta()));
        c.put("threshold", v.threshold());
        c.put("breach", v.breach());
        return c;
    }

    private static String joinBreaches(List<Map<String, Object>> breaches) {
        List<String> parts = new ArrayList<>();
        for (Map<String, Object> b : breaches) {
            parts.add(b.get("label") + " " + b.get("baseline") + "→" + b.get("current")
                    + "（" + (double) b.get("delta") + "，阈值 " + b.get("threshold") + "）");
        }
        return String.join("；", parts);
    }

    @SuppressWarnings("unchecked")
    private static Double layerMetric(Map<String, Object> layers, String block, String key) {
        if (layers == null){ return null; }
        Object b = layers.get(block);
        if (!(b instanceof Map<?, ?> bm)){ return null; }
        Object m = bm.get("metrics");
        if (!(m instanceof Map<?, ?> mm)){ return null; }
        return number(mm.get(key));
    }

    private static Map<String, Double> parseMetrics(String json) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (json == null || json.isBlank()){ return out; }
        try {
            JSONObject o = JSON.parseObject(json);
            for (String k : o.keySet()) {
                Double v = number(o.get(k));
                if (v != null){ out.put(k, v); }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstLayers(String groupsJson) {
        if (groupsJson == null || groupsJson.isBlank()){ return Map.of(); }
        try {
            JSONArray groups = JSON.parseArray(groupsJson);
            if (groups == null || groups.isEmpty()){ return Map.of(); }
            Object layers = groups.getJSONObject(0).get("layers");
            return layers instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        } catch (Exception e) {
            return Map.of();
        }
    }

    private RetrievalEvalRun baselineOf(RetrievalEvalRun run) {
        if (run.getBaselineRunId() != null && !run.getBaselineRunId().isBlank()) {
            RetrievalEvalRun explicit = runMapper.selectById(run.getBaselineRunId());
            if (explicit != null && run.getSetId().equals(explicit.getSetId())
                    && !explicit.getId().equals(run.getId())) { return explicit; }
        }
        return runMapper.selectOne(new LambdaQueryWrapper<RetrievalEvalRun>()
                .eq(RetrievalEvalRun::getSetId, run.getSetId())
                .ne(RetrievalEvalRun::getId, run.getId())
                .in(RetrievalEvalRun::getStatus, "succeeded", "partial")
                .orderByDesc(RetrievalEvalRun::getCreateTime)
                .last("LIMIT 1"));
    }

    private void notifyBlocked(RetrievalEvalSet set, RetrievalEvalRun run, Map<String, Object> gate) {
        try {
            String scope = "当前知识库";
            if (run.getScopeKbId() != null) {
                KnowledgeBase kb = knowledgeBaseMapper.selectById(run.getScopeKbId());
                scope = kb == null ? run.getScopeKbId() : kb.getName();
            }
            String version = set.getVersion() == null ? "—" : "v" + set.getVersion();
            String content = "知识库：" + scope + " · 评估集 " + version + " · "
                    + gate.get("summary") + "。点击查看运行并处理人工豁免。";
            notificationService.createForAdmins(new NotificationService.AdminNotice(Notification.TYPE_EVAL_DECLINE,
                    "检索质量门禁未通过", content, "eval", run.getId(), "eval:gate:" + run.getId()));
        } catch (Exception e) {
            log.debug("[Eval] 门禁通知发送失败（不影响判定）: {}", e.getMessage());
        }
    }

    private static Double number(Object o) {
        if (o instanceof Number n){ return n.doubleValue(); }
        if (o == null){ return null; }
        try {
            return Double.parseDouble(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int intValue(Object o) {
        if (o instanceof Number n){ return n.intValue(); }
        try {
            return o == null ? 0 : Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double round3(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
