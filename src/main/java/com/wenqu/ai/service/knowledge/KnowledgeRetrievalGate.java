package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.service.retrieval.HybridRetrievalService.Hit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.retrieval.RetrievalGate;

/**
 * 知识库检索的分域相关分门：按命中块所属库逐库取门与保底策略并统一收口。
 *
 * <p>从 {@link KnowledgeRetrievalTool} 拆出，工具/咨询来源/试检索共用同一套判据。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeRetrievalGate {

    private final KbRetrievalParamService kbRetrievalParams;

    /** 分域门结果：保留的命中块、是否低置信、本轮实际是否执行过重排。 */
    public record Outcome(List<Hit> hits, boolean lowConfidence, boolean rerankActive) {
    }

    Outcome apply(List<Hit> hits, KnowledgeRetrievalTool.KbScope scope) {
        boolean rerankActive = hits != null && hits.stream().anyMatch(h -> h.rerankScore() != null);
        Map<String, KbRetrievalParamService.Params> gateKbParams = kbRetrievalParams.forScope(
                hits == null ? List.of() : hits.stream().map(Hit::kbId)
                        .filter(k -> k != null && !k.isBlank()).distinct().toList());
        KbRetrievalParamService.Params defParams = kbRetrievalParams.defaults();
        RetrievalGate.Result gate = RetrievalGate.applyPerKb(hits, rerankActive,
                kbId -> gateKbParams.getOrDefault(kbId, defParams));
        int before = hits == null ? 0 : hits.size();
        List<Hit> kept = gate.kept();
        boolean lowConfidence = gate.lowConfidence();
        if (before > 0) {
            log.info("[TOOL-DIAG] 分域门（逐库 rerankActive={} lowConfidence={}）：{} → {} 条",
                    rerankActive, lowConfidence, before, kept.size());
        }
        return new Outcome(kept, lowConfidence, rerankActive);
    }
}
