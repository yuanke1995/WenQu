package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.service.retrieval.HybridRetrievalService.Hit;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool.KbScope;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool.SourceRegistrar;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool.TurnQueryContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.FollowUpQueryRewriter;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.QuerySplitter;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.retrieval.RetrievalFilter;

/**
 * 知识库工具的检索流水线：范围解析、追问改写、混合召回、重排与分域门。
 *
 * <p>从 {@link KnowledgeRetrievalTool} 拆出，把召回编排与结果渲染分离。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeRetrievalPipeline {

    /** 检索流水线结果：命中块、低置信标记，或提前返回的提示文案。 */
    public record Outcome(List<Hit> hits, boolean lowConfidence, String earlyResult) {
    }

    private final HybridRetrievalService hybridRetrievalService;
    private final ConfigService configService;
    private final RerankService rerankService;
    /** 库级检索参数：重排模型按“本轮范围的第一个配了模型的库”收敛（一轮只有一个重排器） */
    private final KbRetrievalParamService kbRetrievalParams;
    /** 本轮原问题的确定性多问切分（只用于诊断与可选分解，不调 LLM） */
    private final QuerySplitter querySplitter;
    /** 追问改写：短词/指代词改写成独立检索词，与原词两路并行召回 */
    private final FollowUpQueryRewriter queryRewriter;
    private final KnowledgeRetrievalGate gate;

    /** 执行一轮检索；空查询由调用方先拦截。 */
    Outcome retrieve(String query, KbScope scope, SourceRegistrar registrar, TurnQueryContext turnQuery) {
        HybridRetrievalService.RetrievalDiag diag = new HybridRetrievalService.RetrievalDiag();
        long t0 = System.currentTimeMillis();
        Object uid = safeUserAttr("uid");
        RetrievalFilter filter = resolveFilter(scope);
        String originalQuery = query.trim();
        // 多问诊断：拆的是本轮用户原问题（不是工具 query）；单问严格短路，diag 里只留一个子问题。
        String questionForSplit = turnQuery == null || turnQuery.question() == null
                ? originalQuery : turnQuery.question();
        var split = querySplitter.analyze(questionForSplit);
        diag.subQueries(split.queries());
        FollowUpQueryRewriter.Result rewrite = rewriteOf(turnQuery, originalQuery, diag);
        if (split.multiQuestion()) {
            log.info("[RAG-SPLIT] applied=false original=\"{}\" subQueries={} reason=diag-only",
                    questionForSplit, split.queries());
        }
        List<Hit> hits;
        try {
            hits = searchHits(originalQuery, scope, rewrite, diag, filter);
        } catch (Exception e) {
            return new Outcome(null, false, "知识库检索失败：" + e.getMessage());
        }
        logDiagnostics(originalQuery, hits, System.currentTimeMillis() - t0, diag, scope);
        RerankOutcome reranked = rerank(hits, scope, originalQuery, registrar);
        KnowledgeRetrievalGate.Outcome gateOutcome = gate.apply(reranked.hits(), scope);
        hits = gateOutcome.hits();
        boolean lowConfidence = gateOutcome.lowConfidence();
        if (hits == null || hits.isEmpty()) {
            return new Outcome(hits, lowConfidence, buildEmptyMessage(diag));
        }
        degradeIfNeeded(gateOutcome, reranked.roundRef(), registrar, lowConfidence);
        return new Outcome(hits, lowConfidence, null);
    }

    /** 重排结果与本轮收敛出的重排模型引用。 */
    private record RerankOutcome(List<Hit> hits, String roundRef) {
    }

    private RerankOutcome rerank(List<Hit> candidates, KbScope scope, String originalQuery,
                                 SourceRegistrar registrar) {
        List<String> hitKbIds = candidates.stream().map(Hit::kbId).toList();
        KbRetrievalParamService.RerankConf conf = kbRetrievalParams.rerankConfFor(
                scope == null ? null : scope.kbIds(), hitKbIds);
        String roundRef = conf != null ? conf.ref()
                : configService.get("rerank.model"); // 覆盖层显式指定（评估/工作流重放）优先级更高，见 rerankConfFor
        if (roundRef != null && !roundRef.isBlank() && registrar != null) {
            registrar.registerRoundRerankModel(roundRef.trim());
        }
        final KbRetrievalParamService.RerankConf finalConf = conf;
        // 重排始终用「用户原问题」：改写只负责扩大召回，不参与相关性判定——
        // 评估实测用改写词重排会把原词能命中的正确块挤出 top5（recall@5 0.5→0），改用原问题后回归消失。
        final String rankQuery = originalQuery;
        List<Hit> hits = kbRetrievalParams.withRerankConf(finalConf,
                () -> rerankService.rankForced(candidates, rankQuery));
        return new RerankOutcome(hits, roundRef);
    }

    private List<Hit> searchHits(String originalQuery, KbScope scope,
                                 FollowUpQueryRewriter.Result rewrite,
                                 HybridRetrievalService.RetrievalDiag diag, RetrievalFilter filter) {
        // adaptiveTopK=true：与主链路同口径，权限/元数据条件剔掉的名额由补采补回（工具结果直接进模型上下文，
        // 召回不足会表现为「知识库里明明有却答不出来」）
        if (rewrite != null && rewrite.applied()) {
            return hybridRetrievalService.searchMulti(
                    List.of(rewrite.query(), originalQuery), diag,
                    scope == null ? null : scope.kbIds(), true, filter);
        }
        return hybridRetrievalService.search(originalQuery, diag,
                scope == null ? null : scope.kbIds(), true, filter);
    }

    private RetrievalFilter resolveFilter(KbScope scope) {
        // 文档级条件直接下传检索层：标签/范围/类型不再召回后回表削薄，而是参与配额计算。
        // @ 知识库收窄编译进同一份 filter（只收窄、不放宽）。
        RetrievalFilter filter = scope == null ? RetrievalFilter.NONE : scope.filter();
        if (scope != null && scope.kbFilter() != null && !scope.kbFilter().isEmpty()) {
            filter = filter.withKbIds(scope.kbFilter());
        }
        return filter;
    }

    private FollowUpQueryRewriter.Result rewriteOf(TurnQueryContext turnQuery, String originalQuery,
                                                   HybridRetrievalService.RetrievalDiag diag) {
        // 追问改写：只在本轮有会话上下文且改写开关打开时启用；改写成功走「改写词 + 原词」两路并行，原词路永远保留。
        if (turnQuery == null || !turnQuery.rewriteEnabled()) {
            return null;
        }
        List<Map<String, Object>> history;
        try {
            history = turnQuery.history() == null ? null : turnQuery.history().get();
        } catch (Exception e) {
            history = null;
            log.warn("[RAG-REWRITE] 读取最近会话历史失败，本轮按原词检索: session={} err={}",
                    turnQuery.sessionId(), e.toString());
        }
        var rewrite = queryRewriter.rewrite(new FollowUpQueryRewriter.RewriteRequest(
                turnQuery.modelRef(), turnQuery.question(), originalQuery, history,
                turnQuery.uid(), turnQuery.sessionId()));
        if (rewrite.applied()) {
            diag.rewriteApplied(rewrite.query(), rewrite.elapsedMs());
        } else {
            diag.rewriteSkipped(rewrite.skipReason(), rewrite.elapsedMs());
        }
        return rewrite;
    }

    private void degradeIfNeeded(KnowledgeRetrievalGate.Outcome gateOutcome, String roundRef,
                                 SourceRegistrar registrar, boolean lowConfidence) {
        // 重排没执行 = 引用门退化到融合分门（minFusionScore，默认 0.5）：词面重叠的弱相关块更容易注册进引用面板。
        // 此前工具链路对此完全静默（主链路 rerankIfNeeded 有提示，但只在主链路有命中时才登记），
        // 用户看到一堆与问题不相关的引用却没有任何说明。这里按同一口径登记可见降级。
        // 但「本轮没绑模型」是设计上的正常态（选了才重排），不是故障——只有本该重排却没跑成才报，
        // 否则每次检索都挂一条 warn「重排不可用」，会把真正的服务故障淹没掉。
        if (!gateOutcome.rerankActive() && registrar != null && roundRef != null && !roundRef.isBlank()) {
            // 此处已退出 withRerankConf 作用域（线程覆盖已撤），必须显式传本轮收敛的引用，
            // 否则按线程覆盖解析必为空，会把「探测/调用失败」误报成「未绑定重排模型」
            String reason = rerankService.debugUnavailableReason(roundRef);
            registrar.degrade("rerankUnavailable",
                    "重排不可用（" + (reason == null ? "本轮未返回重排分" : reason)
                            + "）：本轮引用未做语义筛选，相关性可能偏低");
        }
        if (lowConfidence && registrar != null) {
            registrar.degrade("retrievalLowConfidenceTop1",
                    "检索结果与问题的语义匹配度偏低，仅保留最相关的 1 条作为低置信参考");
        }
    }

    private String buildEmptyMessage(HybridRetrievalService.RetrievalDiag diag) {
        // 透出诊断原因，避免「工具空结果」只能盲猜：向量/关键词路是否失败、库门下推是否失败
        StringBuilder why = new StringBuilder("未在知识库中检索到相关内容");
        StringBuilder reasons = new StringBuilder();
        if (diag.isVectorFailed()){ appendReason(reasons, "向量路失败" + (diag.lastError() != null
            ? "(" + diag.lastError() + ")" : "")); }
        if (diag.isKeywordFailed()){ appendReason(reasons, "关键词路降级/失败"); }
        if (diag.aclPushdownError() != null){ appendReason(reasons, "库门下推失败(" + diag.aclPushdownError() + ")"); }
        if (reasons.length() > 0){ why.append("（").append(reasons).append("）"); }
        return why.toString();
    }

    private static void appendReason(StringBuilder sb, String reason) {
        if (sb.length() > 0){ sb.append("；"); }
        sb.append(reason);
    }

    private void logDiagnostics(String originalQuery, List<Hit> hits, long elapsedMs,
                                HybridRetrievalService.RetrievalDiag diag, KbScope scope) {
        Object uid = safeUserAttr("uid");
        RetrievalFilter filter = resolveFilter(scope);
        String rewrite = diag.rewriteSkipReason() == null && diag.rewrittenQuery() == null ? "off"
                : (diag.isRewriteApplied() ? diag.rewrittenQuery() : diag.rewriteSkipReason());
        String rewriteApplied = "off".equals(rewrite) ? "-" : String.valueOf(diag.isRewriteApplied());
        log.info("[TOOL-DIAG] searchKnowledge query=\"{}\" 融合召回 {} 条耗时"
                        + " {}ms；uid={} dept={} role={} thread={}"
                                + " 向量路失败={}({}) 关键词路失败={} 库门下推失败={} scopeKbIds={} scopeKbFilter={}"
                                        + " filter={} 元数据剔除={} 下推={} 关键词引擎={} 追问改写={}({}) 改写耗时={}ms",
                originalQuery, hits == null ? 0 : hits.size(), elapsedMs,
                uid, safeUserAttr("dept"), safeUserAttr("role"),
                Thread.currentThread().getName(),
                diag.isVectorFailed(), diag.lastError(),
                diag.isKeywordFailed(), diag.aclPushdownError(),
                scope == null ? null : scope.kbIds(),
                scope == null ? null : scope.kbFilter(),
                filterSummary(filter), diag.getMetaFiltered(), diag.filterPushdown(), diag.keywordEngine(),
                rewrite, rewriteApplied, diag.getRewriteElapsedMs());
    }

    /** 诊断日志用的过滤条件摘要（不打印具体标签值之外的用户数据） */
    private static String filterSummary(RetrievalFilter f) {
        if (f == null || f.isEmpty()){ return "none"; }
        return "{kb=" + (f.kbIds() == null ? "*" : f.kbIds().size())
                + ", doc=" + (f.docIds() == null ? "*" : f.docIds().size())
                + ", tags=" + (f.tags() == null ? "*" : f.tags())
                + ", types=" + (f.fileTypes() == null ? "*" : f.fileTypes())
                + ", after=" + f.updatedAfter()
                + ", before=" + f.updatedBefore()
                + ", by=" + f.createdBy() + '}';
    }

    /**
     * 诊断用：读取 RequestUser 的身份属性（ThreadLocal）。
     *工具跑在 boundedElastic 弹性线程上，若身份上下文未随轮次传播过来，这里会是 null/异常，
     * 而 {@code HybridRetrievalService.loadVisibleKbIds()} 恰好依赖同一ThreadLocal，
     * 取空后会 fail-closed 直接返回「不发起任何向量检索」——正是「工具恒空且耗时仅十几毫秒」的成因。
     */
    private static Object safeUserAttr(String attr) {
        try {
            return switch (attr) {
                case "uid" -> com.wenqu.ai.util.RequestUser.uid();
                case "dept" -> com.wenqu.ai.util.RequestUser.departmentId();
                case "role" -> com.wenqu.ai.util.RequestUser.role();
                default -> null;
            };
        } catch (Exception e) {
            return "<" + attr + "读取异常>";
        }
    }
}
