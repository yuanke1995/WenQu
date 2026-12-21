package com.wenqu.ai.service.workflow;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.retrieval.RetrievalGate;
import com.wenqu.ai.util.UntrustedContent;
import com.wenqu.ai.service.retrieval.HybridRetrievalService.Hit;

/**
 * 检索节点执行（从 {@link WorkflowEngine} 抽出）：query 渲染 → 混合检索 → 补重排 → 分域低分门 → topK。
 *
 * <p>三处必须与主问答管线同口径，任何一处漂移都会让「工作流检索」和「聊天检索」给出不同答案：
 * <ul>
 *   <li><b>补重排</b>：{@code search()} 只出融合分；直接拿它过门会让词面重叠的无关块（融合分 0.6+）
 *       盖过真实重排分（~0.000x）。所以先 {@code rankForced} 补一次，失败回退融合分序；</li>
 *   <li><b>分域门</b>：重排分与融合分是两个分布，各走各的门（{@link RetrievalGate#applyPerKb}）；
 *       节点显式声明的 {@code minScore} 作为重排门覆盖，压过库级；</li>
 *   <li><b>注入防护</b>：知识库正文是不可信数据，逐块套 {@link UntrustedContent} 信封。</li>
 * </ul>
 *
 * <p>参数覆盖（重排开关/模型）必须在<b>节点线程内重放</b>——并行分支跑在 reactor 池上，
 * 读不到触发线程的覆盖层。
 */
final class WorkflowRetrievalNode {

    /** 检索节点 topK 上限（单节点召回预算；主链路上限同量级） */
    private static final int MAX_TOPK = 20;

    /** 宿主出口：检索/重排/参数与重放。 */
    interface Host {
        HybridRetrievalService retrieval();

        RerankService rerank();

        KbRetrievalParamService kbParams();

        <T> T withReplay(WorkflowRunCtx ctx, Supplier<T> body);

        Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state);
    }

    /**
     * 知识库检索节点：输出 chunks（结构化列表）/ text（拼接文本，直接可拼 prompt）/ count。
     */
    Function<OverAllState, WorkflowEngine.NodeOut> body(Host host, WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String query = WorkflowEngine.render(WorkflowNodeConfig.cfgStr(n, "query", true),
                    ref -> host.resolveRef(ref, ctx, state));
            Collection<String> kbIds = WorkflowNodeConfig.kbIdsOf(n);
            int topK = WorkflowNodeConfig.cfgInt(n, "topK", 5, 1, MAX_TOPK);
            List<Hit> hits = ranked(host, ctx, query, kbIds);
            Double nodeGate = declaredMinScore(n);
            RetrievalGate.Result gate = gate(host, ctx, hits, nodeGate);
            List<Hit> kept = gate.kept();
            Assembled a = assemble(kept, topK, ctx, gate.lowConfidence());
            if (ctx != null && ctx.imageSink != null && !ctx.imageUrls.isEmpty()){ pushImages(ctx); }
            Map<String, Object> trace = trace(new TraceSpec(query, kbIds, topK, nodeGate,
                    hits.size() - kept.size(), ctx));
            return new WorkflowEngine.NodeOut(
                    Map.of("chunks", a.chunks(), "text", a.text(), "count", a.count()), null, null, trace);
        };
    }

    /** 检索 + 补重排（分域：重排分与融合分各走各的门，见类注释）。 */
    private static List<Hit> ranked(Host host, WorkflowRunCtx ctx, String query, Collection<String> kbIds) {
        List<Hit> hits = host.withReplay(ctx, () -> host.retrieval().search(query, null, kbIds, true));
        if (hits == null || hits.isEmpty()){ return List.of(); }
        final List<Hit> candidates = hits;
        final List<String> hitKbIds = candidates.stream().map(Hit::kbId).toList();
        List<Hit> ranked = host.withReplay(ctx, () -> host.kbParams().withRerankModel(kbIds, hitKbIds,
                () -> host.rerank().rankForced(candidates, query)));
        return ranked == null ? List.of() : ranked;
    }

    /** 分域门逐库生效（与主检索工具/咨询来源同一份 RetrievalGate.applyPerKb 判据）。 */
    private static RetrievalGate.Result gate(Host host, WorkflowRunCtx ctx, List<Hit> hits, Double nodeGate) {
        if (hits.isEmpty()){ return new RetrievalGate.Result(List.of(), 0, false); }
        boolean rerankActive = hits.stream().anyMatch(h -> h.rerankScore() != null);
        List<String> hitKbIds = hits.stream().map(Hit::kbId)
                .filter(k -> k != null && !k.isBlank()).distinct().toList();
        Map<String, KbRetrievalParamService.Params> gateKbParams = host.withReplay(ctx,
                () -> host.kbParams().forScope(hitKbIds));
        KbRetrievalParamService.Params defGateParams = host.withReplay(ctx, host.kbParams()::defaults);
        return RetrievalGate.applyPerKb(hits, rerankActive,
                kbId -> gateKbParams.getOrDefault(kbId, defGateParams), nodeGate);
    }

    /** 拼装结果：chunks（结构化）+ text（带信封的拼接文本）+ 低置信度提示。 */
    private static Assembled assemble(List<Hit> kept, int topK, WorkflowRunCtx ctx, boolean lowConfidence) {
        List<Map<String, Object>> chunks = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        // 知识库节点正文是不可信数据：数据声明 + 逐块信封（UntrustedContent，与主链路检索同口径）
        text.append(UntrustedContent.DATA_RULE).append("\n\n");
        if (lowConfidence) {
            text.append("（低置信度：以下仅 1 条最相关片段，可能不足以回答问题；请如实说明不足，不要臆测。）\n\n");
        }
        int count = 0;
        for (Hit h : kept) {
            if (count >= topK){ break; }
            count++;
            String content = numberImages(h, ctx);
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("title", h.title());
            c.put("titlePath", h.titlePath());
            c.put("content", content);
            c.put("score", h.rerankScore() != null ? h.rerankScore() : h.score());
            chunks.add(c);
            if (h.title() != null && !h.title().isBlank()) {
                text.append("【").append(UntrustedContent.sanitize(h.title())).append("】");
            }
            if (h.titlePath() != null && !h.titlePath().isBlank()) {
                text.append(UntrustedContent.sanitize(h.titlePath())).append("\n");
            }
            if (text.length() > 0 && !text.toString().endsWith("\n")){ text.append("\n"); }
            text.append(UntrustedContent.envelope("工作流知识库节点", content == null ? "" : content)).append("\n\n");
        }
        return new Assembled(chunks, text.toString().trim(), count);
    }

    private record Assembled(List<Map<String, Object>> chunks, String text, int count) {
    }

    /** 对话型接入：编号完成后把累计图片清单推给调用方（sink 抛错不打断节点执行）。 */
    private static void pushImages(WorkflowRunCtx ctx) {
        try {
            ctx.imageSink.accept(List.copyOf(ctx.imageUrls));
        } catch (Exception ignore) {
            // 同 llm 节点 tokenSink 的容错口径：图仍随 done.finalImages 下发，不丢
        }
    }

    /** 检索节点 trace 的组装输入。 */
    private record TraceSpec(String query, Collection<String> kbIds, int topK, Double nodeGate,
                             int skipped, WorkflowRunCtx ctx) {
    }

    private static Map<String, Object> trace(TraceSpec spec) {
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("query", spec.query());
        trace.put("kbIds", spec.kbIds() == null ? "全部知识库" : spec.kbIds());
        trace.put("topK", spec.topK());
        if (spec.nodeGate() != null && spec.nodeGate() > 0){ trace.put("minScore", spec.nodeGate()); }
        if (spec.skipped() > 0){ trace.put("lowScoreSkipped", spec.skipped()); }
        WorkflowRunCtx ctx = spec.ctx();
        if (ctx != null && !ctx.imageUrls.isEmpty()){ trace.put("images", ctx.imageUrls.size()); }
        return trace;
    }

    /** 节点显式声明的低分阈值（config.minScore）；未声明返回 null = 跟随命中库的库级门。 */
    static Double declaredMinScore(WorkflowDsl.Node n) {
        Object v = n.getConfig() == null ? null : n.getConfig().get("minScore");
        return v instanceof Number num ? Math.max(0, num.doubleValue()) : null;
    }

    private static final java.util.regex.Pattern IMG_PLACEHOLDER =
            java.util.regex.Pattern.compile("\\[图片(：.*?)?\\]");

    /**
     * 命中块图片占位编号（镜像 {@code ChatService} 上下文填充的同名逻辑，工作流无片段截取故实现更简）：
     * 把正文里的 [图片] / [图片：描述] 占位按出现顺序配对块内图片 URL，替换为全局编号 [图片N：描述]
     * （N 跨节点连续，挂在 ctx 上）；图片多于占位时剩余的以 [图片N] 追加在块尾（与主链路一致）。
     */
    private static String numberImages(Hit h, WorkflowRunCtx ctx) {
        String raw = h.content() == null ? "" : h.content();
        List<String> urls = h.images();
        if (raw.isEmpty()){ return raw; }
        if (ctx == null || urls == null || urls.isEmpty()){ return raw; }
        java.util.regex.Matcher m = IMG_PLACEHOLDER.matcher(raw);
        StringBuffer sb = new StringBuffer();
        int idx = 0;
        while (m.find()) {
            if (idx >= urls.size()) {
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group()));
                continue;
            }
            String g = m.group();
            String desc = "";
            int colon = g.indexOf("：");
            if (colon >= 0 && g.length() > colon + 2){ desc = g.substring(colon + 1, g.length() - 1).trim(); }
            int seq = ctx.imageUrls.size() + 1;
            ctx.imageUrls.add(urls.get(idx));
            String replacement = desc.isEmpty() ? "[图片" + seq + "]" : "[图片" + seq + "：" + desc + "]";
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(replacement));
            idx++;
        }
        m.appendTail(sb);
        String text = sb.toString();
        if (idx < urls.size()) {
            StringBuilder tail = new StringBuilder(text);
            for (int i = idx; i < urls.size(); i++) {
                tail.append("\n[图片").append(ctx.imageUrls.size() + 1).append("]");
                ctx.imageUrls.add(urls.get(i));
            }
            text = tail.toString();
        }
        return text;
    }
}
