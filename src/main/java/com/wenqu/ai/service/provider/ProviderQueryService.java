package com.wenqu.ai.service.provider;

import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ModelReasoningCatalog;
import com.wenqu.ai.service.ModelProfileResolver;
import com.wenqu.ai.service.ModelReferenceScanner;
import com.wenqu.ai.service.ModelRegistryService;
import com.wenqu.ai.service.ProviderUsageService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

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

    public ResultJson list() {
        String uid = RequestUser.uid();
        List<Map<String, Object>> rows = modelRegistryService.listProviders(uid, RequestUser.role());
        usageService.enrich(rows);
        for (Map<String, Object> row : rows) {
            boolean off = Boolean.FALSE.equals(row.get("enabled"));
            row.put("refCount", off ? referenceScanner.countOf(String.valueOf(row.get("id")), uid) : 0);
        }
        return ResultJson.ok(rows);
    }

    public ResultJson matrix() {
        return ResultJson.ok(usageService.matrix(RequestUser.uid(), RequestUser.role()));
    }

    public ResultJson available(String type) {
        return ResultJson.ok(modelRegistryService.available(type, RequestUser.uid(), RequestUser.role()));
    }

    public ResultJson references(String id) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        return ResultJson.ok(referenceScanner.overviewOf(id, RequestUser.uid()));
    }

    public ResultJson models(String id) {
        ResultJson denied = guard.denyUnlessManageable(id);
        if (denied != null) {
            return denied;
        }
        return ResultJson.ok(modelRegistryService.listModels(id));
    }

    public ResultJson reasoningDialects() {
        return ResultJson.ok(modelRegistryService.reasoningDialectCatalog());
    }

    public ResultJson reasoningDialect(String modelId) {
        ModelRegistryService.ReasoningDialect d = ModelRegistryService.reasoningDialectOf(modelId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("value", d.name());
        out.put("label", modelRegistryService.reasoningDialectCatalog().stream()
                .filter(x -> d.name().equals(x.get("value")))
                .map(x -> String.valueOf(x.get("label")))
                .findFirst().orElse(d.name()));
        out.put("reasoningLevels", ModelProfileResolver.suggestedReasoningLevels(modelId));
        out.put("contextWindow", ModelProfileResolver.suggestedContextWindow(modelId));
        out.put("maxOutput", ModelProfileResolver.suggestedMaxOutput(modelId));
        out.put("thinking", ModelReasoningCatalog.guessThinking(modelId));
        out.put("visionCapable", ModelRegistryService.guessVisionCapable(modelId));
        return ResultJson.ok(out);
    }
}
