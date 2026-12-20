package com.wenqu.ai.service.provider;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ModelReasoningCatalog;
import com.wenqu.ai.service.ModelProfileResolver;
import com.wenqu.ai.service.ModelReferenceScanner;
import com.wenqu.ai.service.ModelRegistryService;
import com.wenqu.ai.service.ProviderUsageService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.provider.ProviderReasoningDialectVo;
import com.wenqu.ai.vo.provider.ProviderReasoningSuggestionVo;
import com.wenqu.ai.vo.provider.ProviderReferencesVo;
import com.wenqu.ai.vo.provider.ProviderMatrixGroupVo;
import com.wenqu.ai.vo.provider.ProviderGroupVo;
import com.wenqu.ai.vo.provider.ProviderRowVo;
import com.wenqu.ai.vo.provider.ProviderModelRowVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 供应商只读查询：列表（含停用引用数）、模型矩阵、可用模型、被引用清单、模型列表、思考方言目录/判定。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class ProviderQueryService {

    private final ProviderAccessGuard guard;
    private final ModelRegistryService modelRegistryService;
    private final ProviderUsageService usageService;
    private final ModelReferenceScanner referenceScanner;

    public ResultJson<List<ProviderRowVo>> list() {
        String uid = RequestUser.uid();
        List<ProviderRowVo> rows = modelRegistryService.listProviders(uid, RequestUser.role());
        Map<String, Long> calls = usageService.callsByProvider();
        List<ProviderRowVo> out = new ArrayList<>(rows.size());
        for (ProviderRowVo row : rows) {
            // 停用不是终点：卡片要能持续提醒还剩几处没改干净；启用中的行不扫，省掉每页五张表的全量查询
            int refCount = row.enabled() ? 0 : referenceScanner.countOf(row.id(), uid);
            out.add(row.withUsageAndRef(calls.getOrDefault(row.id(), 0L), refCount));
        }
        return ResultJson.ok(out);
    }

    public ResultJson<List<ProviderMatrixGroupVo>> matrix() {
        return ResultJson.ok(usageService.matrix(RequestUser.uid(), RequestUser.role()));
    }

    public ResultJson<List<ProviderGroupVo>> available(String type) {
        return ResultJson.ok(modelRegistryService.available(type, RequestUser.uid(), RequestUser.role()));
    }

    public ResultJson<ProviderReferencesVo> references(String id) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        return ResultJson.ok(referenceScanner.overviewOf(id, RequestUser.uid()));
    }

    public ResultJson<List<ProviderModelRowVo>> models(String id) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        return ResultJson.ok(modelRegistryService.listModels(id));
    }

    public ResultJson<List<ProviderReasoningDialectVo>> reasoningDialects() {
        return ResultJson.ok(modelRegistryService.reasoningDialectCatalog());
    }

    public ResultJson<ProviderReasoningSuggestionVo> reasoningDialect(String modelId) {
        ModelRegistryService.ReasoningDialect d = ModelRegistryService.reasoningDialectOf(modelId);
        return ResultJson.ok(new ProviderReasoningSuggestionVo(
                d.name(),
                modelRegistryService.reasoningDialectCatalog().stream()
                        .filter(x -> d.name().equals(x.value()))
                        .map(ProviderReasoningDialectVo::label)
                        .findFirst().orElse(d.name()),
                ModelProfileResolver.suggestedReasoningLevels(modelId),
                ModelProfileResolver.suggestedContextWindow(modelId),
                ModelProfileResolver.suggestedMaxOutput(modelId),
                ModelReasoningCatalog.guessThinking(modelId),
                ModelRegistryService.guessVisionCapable(modelId)));
    }
}
