package com.wenqu.ai.service.kbadmin;

import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.config.ConfigSchemaService;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.document.DocumentService;
import com.wenqu.ai.service.knowledge.KbParamCodec;
import com.wenqu.ai.service.knowledge.KbRetrievalParamService;
import com.wenqu.ai.service.document.OcrEngineCatalogService;
import com.wenqu.ai.vo.kb.KbParseEngineVo;
import com.wenqu.ai.vo.kb.KbParseEnginesVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 知识库参数元信息：库级参数默认值（新建预填/占位符）、参数说明文案、版面解析引擎目录。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseParamService {

    private final DocumentService documentService;
    private final KbRetrievalParamService kbRetrievalParams;
    private final ConfigSchemaService configSchemaService;
    private final OcrEngineCatalogService ocrEngineCatalog;

    public ResultJson paramDefaults() {
        Map<String, String> out = new LinkedHashMap<>();
        out.putAll(documentService.parseParamDefaults());
        KbRetrievalParamService.Params q = kbRetrievalParams.defaults();
        out.put(KbParamCodec.VEC_THRESHOLD, String.valueOf(q.vecThreshold()));
        out.put(KbParamCodec.VECTOR_WEIGHT, String.valueOf(q.vectorWeight()));
        out.put(KbParamCodec.KEYWORD_WEIGHT, String.valueOf(q.keywordWeight()));
        out.put(KbParamCodec.RERANK_MODEL, "");
        out.put(KbParamCodec.RERANK_MIN_HITS, String.valueOf(ConfigDefaults.RERANK_MIN_HITS));
        out.put(KbParamCodec.RERANK_MAX_HITS, String.valueOf(ConfigDefaults.RERANK_MAX_HITS));
        out.put(KbParamCodec.VECTOR_TOP_K, String.valueOf(q.vectorTopK()));
        out.put(KbParamCodec.KEYWORD_LIMIT, String.valueOf(q.keywordLimit()));
        out.put(KbParamCodec.MIN_CONTEXT_SCORE, String.valueOf(q.minContextScore()));
        out.put(KbParamCodec.MIN_FUSION_SCORE, String.valueOf(q.minFusionScore()));
        out.put(KbParamCodec.LOW_CONFIDENCE_POLICY, String.valueOf(q.lowConfidencePolicy()));
        out.put(KbParamCodec.TOP1_FLOOR, String.valueOf(q.top1Floor()));
        out.put(KbParamCodec.GRAPH_EXPAND_TOP_K, String.valueOf(ConfigDefaults.GRAPH_EXPAND_TOP_K));
        return ResultJson.ok(out);
    }

    public ResultJson<KbParseEnginesVo> parseEngines(boolean refresh) {
        return ResultJson.ok(new KbParseEnginesVo(ocrEngineCatalog.layoutEngines(refresh).stream()
                .map(e -> new KbParseEngineVo(e.id(), e.label(), e.status(), e.reason()))
                .toList()));
    }

    public ResultJson paramTips() {
        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(DocumentService.PARSE_PARAM_KEYS);
        keys.addAll(KbParamCodec.KEYS);
        Map<String, String> out = new LinkedHashMap<>(configSchemaService.tipsByKey(keys));
        for (Map.Entry<String, String> e : DocumentService.PARSE_PARAM_TIPS.entrySet()) {
            if (out.containsKey(e.getKey())) {
                continue;
            }
            String text = configSchemaService.tipsOf(List.of(e.getValue())).get(e.getValue());
            if (text != null && !text.isBlank()) {
                out.put(e.getKey(), text);
            }
        }
        return ResultJson.ok(out);
    }
}
