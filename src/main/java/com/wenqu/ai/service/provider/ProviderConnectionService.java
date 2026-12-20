package com.wenqu.ai.service.provider;

import com.wenqu.ai.dto.ProviderTestRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ConnectivityProbeService;
import com.wenqu.ai.service.ModelQuotaGuard;
import com.wenqu.ai.service.ModelQuotaService;
import com.wenqu.ai.service.ModelRegistryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 供应商连通性测试（先测后存）：按模型类型选探测方式、掩码 Key 回退库中真实密钥、
 * 探测结果同步额度状态（充值/换 Key 后测一次即解除禁选，额度不足也立即登记）。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class ProviderConnectionService {

    private final ProviderAccessGuard guard;
    private final ModelRegistryService modelRegistryService;
    private final ConnectivityProbeService connectivityProbeService;
    private final ModelQuotaService quotaService;

    public ResultJson test(ProviderTestRequest body) {
        String providerId = body == null ? null : body.getProviderId();
        String modelType = body == null ? null : body.getModelType();
        String baseUrl = body == null ? null : body.getBaseUrl();
        String apiKey = body == null ? null : body.getApiKey();
        String model = body == null ? null : body.getModel();
        if (needsStoredKey(providerId, apiKey)) {
            ResultJson denied = guard.denyUnlessManageable(providerId);
            if (denied != null) {
                return denied;
            }
            apiKey = modelRegistryService.decryptedApiKey(providerId);
        }
        String path = body == null ? null : body.getCompletionsPath();
        Map<String, Object> probe = connectivityProbeService.probe(probeGroup(modelType), baseUrl, apiKey, model, path);
        if (providerId != null && !providerId.isBlank()) {
            applyQuotaState(providerId, model, probe);
        }
        return ResultJson.ok(probe);
    }

    private static boolean needsStoredKey(String providerId, String apiKey) {
        if (providerId == null || providerId.isBlank()) {
            return false;
        }
        return apiKey == null || apiKey.isBlank() || apiKey.startsWith("****");
    }

    private void applyQuotaState(String providerId, String model, Map<String, Object> probe) {
        boolean available = Boolean.TRUE.equals(probe.get("available"));
        String detail = probe.get("detail") == null ? null : String.valueOf(probe.get("detail"));
        if (available) {
            quotaService.markRecovered(providerId);
        } else if (ModelQuotaGuard.isQuotaExhausted(
                new IllegalStateException(detail == null ? "" : detail))) {
            quotaService.markExhausted(providerId, model, detail);
        }
    }

    private static String probeGroup(String modelType) {
        return switch (modelType == null ? "" : modelType) {
            case ModelRegistryService.TYPE_VISION, ModelRegistryService.TYPE_OCR -> "vision";
            case ModelRegistryService.TYPE_EMBEDDING -> "embedding";
            case ModelRegistryService.TYPE_RERANK -> "rerank";
            case ModelRegistryService.TYPE_OMNI -> "chat";
            case ModelRegistryService.TYPE_AUDIO -> "audio";
            default -> "chat";
        };
    }
}
