package com.wenqu.ai.service.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;

/**
 * 检索相关度门（单一实现）：主检索工具、工作流检索节点、子智能体咨询来源、联网搜索
 * 此前各写一遍过滤流，口径一漂就会出现「同一条块在工具里被门掉、在引用面板里却保留」。
 *
 * <p>两档分域是既有语义，不能合并：重排分走 {@code retrieval.minContextScore}，
 * 未重排（关闭/失败回退）的融合分走 {@code retrieval.minFusionScore}——两个分值域分布不同。
 * 重排已实际执行时，未拿到重排分的尾部候选不得借融合门入场（单侧约束）。
 *
 * <p>低分保底（{@code retrieval.lowConfidencePolicy=top1}，默认）解决的是「隐性问答」被
 * 绝对门全杀：问题问的是块里的隐性信息（如「引用的诗词是什么」），重排只给部分匹配分
 * （实测 0.192），绝对门 0.6 会把唯一正确块也丢掉。保底只在**全灭**时启用，且只留 1 条，
 * 由调用方显形「低置信」——不按比例放开一批，避免把噪声一起带进引用面板。
 *
 * <p>重排没跑成（rerankActive=false）时不保底：那说明重排链路异常，不能让「重排坏了」
 * 演成「什么都搜到」，继续按融合门处理。
 *
 * @author yuanke
 */
public final class RetrievalGate {

    /** kept=实际保留；dropped=被门掉的数量；lowConfidence=是否走了 top-1 保底 */
    public record Result(List<HybridRetrievalService.Hit> kept, int dropped, boolean lowConfidence) {
    }

    private RetrievalGate() {
    }

    /**
     * @param hits         候选（重排执行过时已按重排分排序；未排序也安全，best 按分值取）
     * @param rerankGate   重排分门（≤0=该域关门）
     * @param fusionGate   融合分门（≤0=该域关门）
     * @param rerankActive 本轮是否实际拿到重排分
     * @param policy       低分策略：top1=全灭时保底 1 条；off/空=不保底
     * @param top1Floor    保底最低分（低于它视为没有相关内容）
     */
    /** 检索门禁判定参数：命中集 + 重排/融合双门 + 是否重排 + 低分策略与保底阈值。 */
    public record GateSpec(List<HybridRetrievalService.Hit> hits, double rerankGate, double fusionGate,
                           boolean rerankActive, String policy, double top1Floor) {
    }

    public static Result apply(GateSpec spec) {
        List<HybridRetrievalService.Hit> hits = spec.hits();
        if (hits == null || hits.isEmpty()){ return new Result(List.of(), 0, false); }

        List<HybridRetrievalService.Hit> passed = passedHits(spec);
        if (!passed.isEmpty()){ return new Result(passed, hits.size() - passed.size(), false); }

        return topOneFallback(hits, spec.rerankActive(), spec.policy(), spec.top1Floor());
    }

    private static List<HybridRetrievalService.Hit> passedHits(GateSpec spec) {
        List<HybridRetrievalService.Hit> passed = new ArrayList<>(spec.hits().size());
        for (HybridRetrievalService.Hit h : spec.hits()) {
            if (spec.rerankActive() && h.rerankScore() == null){ continue; }
            double score = h.rerankScore() != null ? h.rerankScore() : h.score();
            double gate = h.rerankScore() != null ? spec.rerankGate() : spec.fusionGate();
            if (gate <= 0 || score >= gate){ passed.add(h); }
        }
        return passed;
    }

    private static Result topOneFallback(List<HybridRetrievalService.Hit> hits, boolean rerankActive,
                                         String policy, double top1Floor) {
        if (rerankActive && top1Enabled(policy)) {
            HybridRetrievalService.Hit best = bestByRerank(hits);
            if (best != null && best.rerankScore() >= Math.max(0, top1Floor)) {
                return new Result(List.of(best), hits.size() - 1, true);
            }
        }
        return new Result(List.of(), hits.size(), false);
    }

    /** 在候选里挑重排分最高的一条（无重排分的跳过）；没有可用候选返回 null */
    private static HybridRetrievalService.Hit bestByRerank(List<HybridRetrievalService.Hit> hits) {
        HybridRetrievalService.Hit best = null;
        for (HybridRetrievalService.Hit h : hits) {
            if (h.rerankScore() == null){ continue; }
            if (best == null || h.rerankScore() > best.rerankScore()){ best = h; }
        }
        return best;
    }

    private static HybridRetrievalService.Hit betterOf(HybridRetrievalService.Hit best,
                                                       List<HybridRetrievalService.Hit> candidates) {
        HybridRetrievalService.Hit chosen = best;
        for (HybridRetrievalService.Hit h : candidates) {
            if (h.rerankScore() == null){ continue; }
            if (chosen == null || h.rerankScore() > chosen.rerankScore()){ chosen = h; }
        }
        return chosen;
    }

    /** 是否启用 top-1 保底（默认 top1；空/off 视为关闭） */
    public static boolean top1Enabled(String policy) {
        return policy != null && "top1".equalsIgnoreCase(policy.trim());
    }

    /**
     * 逐库门：按命中块所属库取<b>各自的</b>门值与保底策略（库级检索参数，见 {@link KbParamCodec}），
     * 分组过门后合并。保底只在整个候选全灭时判一次、最多留 1 条——各组都全灭时，
     * 在「库策略启用保底」的组里取重排分最高的一条，且须过其所属库的保底最低分
     * （不能让关了保底的库的块借别组的策略入场）。
     *
     * @param paramsOf 命中块所属库 kbId → 该库生效参数；kbId 解析不出时调用方应给内置默认
     */
    public static Result applyPerKb(List<HybridRetrievalService.Hit> hits, boolean rerankActive,
                                    Function<String, KbRetrievalParamService.Params> paramsOf) {
        return applyPerKb(hits, rerankActive, paramsOf, null);
    }

    /**
     * 带「显式重排分门」的重载：调用方级声明（如工作流节点 config.minScore）优先于库级门。
     * <p>融合分门、低分保底策略与保底最低分仍逐库取——两个分值域分布不同，不能共用一个门。
     *
     * @param rerankGateOverride 非 null 时覆盖各命中库的 {@code retrieval.minContextScore}；null=逐库取
     */
    public static Result applyPerKb(List<HybridRetrievalService.Hit> hits, boolean rerankActive,
                                    Function<String, KbRetrievalParamService.Params> paramsOf,
                                    Double rerankGateOverride) {
        if (hits == null || hits.isEmpty()){ return new Result(List.of(), 0, false); }
        // 按所属库分组，各组用自己的门值过门（组内不保底——保底是「整个候选面全灭」的语义，合并层统一判）
        Map<String, List<HybridRetrievalService.Hit>> groups = groupByKb(hits);
        List<HybridRetrievalService.Hit> kept = keptAcrossGroups(
                groups, rerankActive, paramsOf, rerankGateOverride);
        if (!kept.isEmpty()){ return new Result(kept, hits.size() - kept.size(), false); }
        return perKbFallback(hits, groups, rerankActive, paramsOf);
    }

    private static Map<String, List<HybridRetrievalService.Hit>> groupByKb(
            List<HybridRetrievalService.Hit> hits) {
        Map<String, List<HybridRetrievalService.Hit>> groups = new LinkedHashMap<>();
        for (HybridRetrievalService.Hit h : hits) {
            groups.computeIfAbsent(h.kbId() == null ? "" : h.kbId(), k -> new ArrayList<>()).add(h);
        }
        return groups;
    }

    private static List<HybridRetrievalService.Hit> keptAcrossGroups(
            Map<String, List<HybridRetrievalService.Hit>> groups, boolean rerankActive,
            Function<String, KbRetrievalParamService.Params> paramsOf, Double rerankGateOverride) {
        List<HybridRetrievalService.Hit> kept = new ArrayList<>();
        for (Map.Entry<String, List<HybridRetrievalService.Hit>> g : groups.entrySet()) {
            KbRetrievalParamService.Params p = paramsOf.apply(g.getKey().isEmpty() ? null : g.getKey());
            double rerankGate = rerankGateOverride != null ? rerankGateOverride : p.minContextScore();
            kept.addAll(apply(new GateSpec(g.getValue(), rerankGate, p.minFusionScore(),
                    rerankActive, "off", 0)).kept());
        }
        return kept;
    }

    private static Result perKbFallback(List<HybridRetrievalService.Hit> hits,
                                        Map<String, List<HybridRetrievalService.Hit>> groups,
                                        boolean rerankActive,
                                        Function<String, KbRetrievalParamService.Params> paramsOf) {
        if (rerankActive) {
            HybridRetrievalService.Hit best = bestAcrossGroups(groups, paramsOf);
            if (best != null) {
                double floor = paramsOf.apply(best.kbId()).top1Floor();
                if (best.rerankScore() >= Math.max(0, floor)) {
                    return new Result(List.of(best), hits.size() - 1, true);
                }
            }
        }
        return new Result(List.of(), hits.size(), false);
    }

    private static HybridRetrievalService.Hit bestAcrossGroups(
            Map<String, List<HybridRetrievalService.Hit>> groups,
            Function<String, KbRetrievalParamService.Params> paramsOf) {
        HybridRetrievalService.Hit best = null;
        for (Map.Entry<String, List<HybridRetrievalService.Hit>> g : groups.entrySet()) {
            KbRetrievalParamService.Params p = paramsOf.apply(g.getKey().isEmpty() ? null : g.getKey());
            if (!top1Enabled(p.lowConfidencePolicy())){ continue; }
            best = betterOf(best, g.getValue());
        }
        return best;
    }
}
