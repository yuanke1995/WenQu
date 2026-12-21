package com.wenqu.ai.agent.chat;

import com.wenqu.ai.agent.subagent.SubAgentConsultService;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.knowledge.KnowledgeRetrievalTool;
import com.wenqu.ai.service.retrieval.RerankService;
import com.wenqu.ai.service.retrieval.RetrievalGate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 被咨询子智能体交回资料的登记协作者：按父轮问题重排、过门、按配额筛除后
 * 走工具命中注册路径续编父轮引用编号。
 *
 * <p>从 {@link TurnSourceRegistry} 拆出，收敛单类复杂度与耦合；引用编号、去重表与配额仍由引用池持有。
 *
 * @author yuanke
 */
final class ConsultSourceRegistrar {

    private final TurnSourceRegistry registry;
    private final ConfigService configService;
    private final RerankService rerankService;
    private final KbRetrievalParamService kbRetrievalParams;

    ConsultSourceRegistrar(TurnSourceRegistry registry, ConfigService configService,
                           RerankService rerankService, KbRetrievalParamService kbRetrievalParams) {
        this.registry = registry;
        this.configService = configService;
        this.rerankService = rerankService;
        this.kbRetrievalParams = kbRetrievalParams;
    }

    /**
     * 被咨询方交回的资料<b>整批</b>登记进父轮引用表。
     * <p>子轮那份来源转成命中块后走与精确检索工具同一条注册路径续编号，于是父轮正文里的 [N]
     * 指得到真身、卡片也标得出来路。转不成命中块（缺 knowledgeId）的丢弃——调用方据此不提这一条，
     * 而不是给模型一个点开是空的角标。
     * <p><b>为什么必须在这里加门</b>：子轮的门是<b>子轮问题</b>的门（它的检索工具按它自己的提问
     * 过滤过），父轮引用面板的门必须是<b>父轮问题</b>的门。若直接全量搬入，子轮按自己问题筛出的
     * 资料会原样进父轮面板，与父轮问题无关；同批块在主管线按用户问题重排后会被门掉，
     * 两条路标准不一。
     * <p>门与配额和主管线上下文填充逐条同口径：按父轮问题批量重排（{@code rankForced}），
     * 重排分走 {@code retrieval.minContextScore}、未重排的融合分走 {@code retrieval.minFusionScore}，
     * 重排实际执行过则窗口外尾部不借融合门入场；再叠单文档块数配额（CONTEXT_MAX_BLOCKS_PER_DOC，
     * 平台常量默认 0=不限制）、单库块数配额（CONTEXT_MAX_BLOCKS_PER_KB，同口径；面板已有来源也占配额）与单次咨询总量
     * {@code context.maxContextHits}（个人专属键：取本人个人设置值，未设置回落内置默认 8）。重排不可用时不臆造分数，按融合门 + 配额兜底（与主管线
     * 「重排不可用」同语义），并留 info 日志说明本轮未做相关度重排。
     *
     * @return 实际登记（或复用既有编号）的条目，供回报文本列给模型；被门/配额滤掉的不出现在内
     */
    List<SubAgentConsultService.SourceSink.Registered> registerConsultedSources(
            List<Map<String, Object>> childSources) {
        if (childSources == null || childSources.isEmpty()){ return List.of(); }
        List<HybridRetrievalService.Hit> initial = collectConsultCandidates(childSources);
        if (initial.isEmpty()){ return List.of(); }

        // 1. 按父轮问题批量重排（与主管线 subHits 并入前同口径）。
        // 模型用轮级登记（检索工具收敛后回填）：此处跑在检索工具线程之外，rerank.model
        // 的线程覆盖已撤，读不到覆盖层；本轮没收敛出模型（或智能体强制关）则按融合分门登记。
        String question = registry.question();
        boolean rerankAvailable = question != null && !question.isBlank() && registry.roundRerankModel != null;
        List<HybridRetrievalService.Hit> candidates = rerankConsultCandidates(initial, rerankAvailable, question);
        boolean rerankActive = rerankAvailable && candidates.stream().anyMatch(h -> h.rerankScore() != null);

        // 2. 分域门 + 配额（口径与主管线上下文填充一致：一个面板一把尺）。门值逐库生效——
        //    按候选块所属库取各自的库级门与保底策略（显式覆盖>库级 JSON>内置默认），统一走 RetrievalGate.applyPerKb
        RetrievalGate.Result gateResult = applyConsultGate(candidates, rerankActive, question);
        candidates = gateResult.kept();
        int maxBlocksPerDoc = ConfigDefaults.CONTEXT_MAX_BLOCKS_PER_DOC;
        int maxBlocksPerKb = ConfigDefaults.CONTEXT_MAX_BLOCKS_PER_KB;
        int maxPerConsult = Math.max(1, configService.getInt("context.maxContextHits", 8));
        Map<String, Integer> docCount = new HashMap<>();
        Map<String, Integer> kbCount = new HashMap<>();
        // 面板已有来源也占配额：不清零计数，按现有 sources 播种（否则"检索占满 + 咨询再补"同库仍会刷屏）
        seedPanelQuota(docCount, kbCount, maxBlocksPerDoc, maxBlocksPerKb);
        Quota quota = new Quota(maxBlocksPerDoc, maxBlocksPerKb, docCount, kbCount);
        // 候选的 kbId 一次批量取（逐条查缓存也是一人一次 IO，批量是一轮一次）
        Map<String, String> candKbIds = loadCandidateKbIds(candidates);

        List<SubAgentConsultService.SourceSink.Registered> out = new ArrayList<>();
        int filtered = gateResult.dropped();
        for (HybridRetrievalService.Hit h : candidates) {
            if (out.size() >= maxPerConsult) {
                registry.logInfo("[CONSULT] 单次咨询引用达上限 {}，剩余不再登记", maxPerConsult);
                break;
            }
            String docId = h.docId();
            String kbId = docId == null ? null : candKbIds.get(docId);
            if (!admitByQuota(docId, kbId, quota)) {
                filtered++;
                continue;
            }
            KnowledgeRetrievalTool.SourceRegistrar.Registration reg =
                    registry.registerToolSource(h, h.content() == null ? "" : h.content());
            out.add(new SubAgentConsultService.SourceSink.Registered(
                    reg.ref(), h.title() == null ? "资料" : h.title()));
        }
        registry.logInfo("[CONSULT] 咨询来源按父轮问题过滤：候选 {} → 登记 {}（滤掉 {}，rerankActive={}，问题=\"{}\"）",
                candidates.size(), out.size(), filtered, rerankActive, question);
        return out;
    }

    /** 子轮来源 Map 列表 → 可登记命中块（缺 knowledgeId 的丢弃）。 */
    private static List<HybridRetrievalService.Hit> collectConsultCandidates(
            List<Map<String, Object>> childSources) {
        List<HybridRetrievalService.Hit> candidates = new ArrayList<>();
        for (Map<String, Object> src : childSources) {
            HybridRetrievalService.Hit h = TurnSourceRegistry.hitFromChildSource(src);
            if (h != null && h.knowledgeId() != null){ candidates.add(h); }
        }
        return candidates;
    }

    /** 按父轮问题重排咨询来源；无可用的轮级重排模型时原样返回并按融合分门登记。 */
    private List<HybridRetrievalService.Hit> rerankConsultCandidates(
            List<HybridRetrievalService.Hit> input, boolean rerankAvailable, String question) {
        if (rerankAvailable) {
            return rerankService.rankForced(input, question, registry.roundRerankModel);
        }
        registry.logInfo("[CONSULT] 重排不可用（本轮无重排模型或已强制关），咨询来源按融合分门 + 配额登记（{} 条候选）",
                input.size());
        return input;
    }

    /** 逐库取门值并应用分域门，返回保留/滤掉结果。 */
    private RetrievalGate.Result applyConsultGate(List<HybridRetrievalService.Hit> candidates,
                                                  boolean rerankActive, String question) {
        Map<String, KbRetrievalParamService.Params> gateKbParams = kbRetrievalParams.forScope(
                candidates.stream().map(HybridRetrievalService.Hit::kbId)
                        .filter(k -> k != null && !k.isBlank()).distinct().toList());
        KbRetrievalParamService.Params defGateParams = kbRetrievalParams.defaults();
        RetrievalGate.Result gateResult = RetrievalGate.applyPerKb(candidates, rerankActive,
                kbId -> gateKbParams.getOrDefault(kbId, defGateParams));
        if (gateResult.lowConfidence()) {
            registry.logInfo("[CONSULT] 父轮问题与咨询来源语义匹配偏低，按 top-1 保底登记 1 条（问题=\"{}\"）", question);
        }
        return gateResult;
    }

    /** 按现有 sources 播种文档/知识库配额计数（面板已有来源也占配额）。 */
    private void seedPanelQuota(Map<String, Integer> docCount, Map<String, Integer> kbCount,
                                int maxBlocksPerDoc, int maxBlocksPerKb) {
        if (maxBlocksPerDoc <= 0 && maxBlocksPerKb <= 0) { return; }
        synchronized (registry.sources) {
            Set<String> docIds = collectPanelDocIds();
            if (!docIds.isEmpty() && registry.docMetaCache != null) {
                for (Map.Entry<String, String> e : registry.docMetaCache.getKbIds(docIds).entrySet()) {
                    kbCount.merge(e.getValue(), 1, Integer::sum);
                }
            }
            for (Map<String, Object> s : registry.sources) {
                Object d = s.get("docId");
                if (d != null && !String.valueOf(d).isBlank()) {
                    docCount.merge(String.valueOf(d), 1, Integer::sum);
                }
            }
        }
    }

    /** 取面板现有来源里的非空 docId 集合（调用方须持 sources 锁）。 */
    private Set<String> collectPanelDocIds() {
        Set<String> docIds = new HashSet<>();
        for (Map<String, Object> s : registry.sources) {
            Object d = s.get("docId");
            if (d != null && !String.valueOf(d).isBlank()){ docIds.add(String.valueOf(d)); }
        }
        return docIds;
    }

    /** 候选的 kbId 一次批量取（逐条查缓存也是一人一次 IO，批量是一轮一次）。 */
    private Map<String, String> loadCandidateKbIds(List<HybridRetrievalService.Hit> candidates) {
        if (registry.docMetaCache == null) { return Map.of(); }
        return registry.docMetaCache.getKbIds(candidates.stream()
                .map(HybridRetrievalService.Hit::docId)
                .filter(d -> d != null && !d.isBlank())
                .collect(Collectors.toSet()));
    }

    /** 单文档/单库块数配额限值与当前占用计数。 */
    private record Quota(int maxBlocksPerDoc, int maxBlocksPerKb,
                         Map<String, Integer> docCount, Map<String, Integer> kbCount) {
    }

    /** 单文档/单库块数配额判定：通过则计数已占用，不通过则回滚本次计数。 */
    private static boolean admitByQuota(String docId, String kbId, Quota quota) {
        Map<String, Integer> docCount = quota.docCount();
        Map<String, Integer> kbCount = quota.kbCount();
        if (quota.maxBlocksPerDoc() > 0 && docId != null && !docId.isBlank()
                && docCount.merge(docId, 1, Integer::sum) > quota.maxBlocksPerDoc()) {
            docCount.merge(docId, -1, Integer::sum);
            return false;
        }
        if (quota.maxBlocksPerKb() > 0 && kbId != null
                && kbCount.merge(kbId, 1, Integer::sum) > quota.maxBlocksPerKb()) {
            kbCount.merge(kbId, -1, Integer::sum);
            if (docId != null && !docId.isBlank()){ docCount.merge(docId, -1, Integer::sum); }
            return false;
        }
        return true;
    }
}
