package com.wenqu.ai.service.model;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.mapper.ProviderMapper;
import com.wenqu.ai.model.ModelInfo;
import com.wenqu.ai.model.Provider;
import com.wenqu.ai.vo.provider.ProviderRemoteModelVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import com.wenqu.ai.service.config.ConfigCryptoService;
import com.wenqu.ai.service.openai.DynamicOpenAiChatModel;

/**
 * 远程拉取供应商网关的模型列表（GET {baseUrl}/v1/models），返回候选清单（不入库）。
 *
 * <p>从 {@link ModelRegistryService} 拆出，保持响应解析与错误文案口径不变。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ModelRemoteModelFetcher {

    private final ProviderMapper providerMapper;
    private final ConfigCryptoService crypto;

    /**
     * 远程拉取网关模型列表（GET {baseUrl}/v1/models，Bearer 鉴权），返回候选清单（不入库）：
     * {modelId, guessedType(名称启发式自动分类), exists(是否已登记)}。
     * 网关未实现 /v1/models 时抛出带原因的异常（前端提示改用手动添加）。
     */
    List<ProviderRemoteModelVo> fetchRemoteModels(String providerId, String baseUrl, String rawApiKey,
                                                  Function<String, List<ModelInfo>> modelsOf) {
        String key = resolveApiKey(providerId, rawApiKey);
        String url = normalizeBaseUrl(baseUrl);
        String body = requestModels(url, key);
        if (body == null || body.isBlank()){ throw new IllegalArgumentException("网关返回为空"); }
        return parseModels(body, url, providerId, modelsOf);
    }

    private String resolveApiKey(String providerId, String rawApiKey) {
        // 编辑已存供应商且 Key 为掩码/空 → 用库中真实 Key
        String key = rawApiKey;
        if (providerId != null && !providerId.isBlank() && (key == null || key.isBlank() || key.startsWith("****"))) {
            Provider p = providerMapper.selectById(providerId);
            if (p != null){ key = crypto.decrypt(p.getApiKey()); }
        }
        return key;
    }

    private static String normalizeBaseUrl(String baseUrl) {
        String url = baseUrl == null ? "" : baseUrl.trim();
        while (url.endsWith("/")){ url = url.substring(0, url.length() - 1); }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("网关地址需以 http:// 或 https:// 开头");
        }
        return url;
    }

    private static String requestModels(String url, String key) {
        String[] np = DynamicOpenAiChatModel.normalize(url, "", "/v1/models", "/models");
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(10000);
        try {
            return RestClient.builder().requestFactory(factory).build().get()
                    .uri(np[0] + np[1])
                    .header("Authorization", "Bearer " + (key == null ? "" : key))
                    .retrieve().body(String.class);
        } catch (RestClientResponseException e) {
            throw new IllegalArgumentException("网关返回 " + e.getStatusCode().value() + "："
                    + trim(e.getResponseBodyAsString()));
        } catch (Exception e) {
            throw new IllegalArgumentException("无法连接网关：" + trim(rootMessage(e)));
        }
    }

    private List<ProviderRemoteModelVo> parseModels(String body, String url, String providerId,
                                                    Function<String, List<ModelInfo>> modelsOf) {
        try {
            JSONObject root = JSON.parseObject(body);
            JSONArray data = root.getJSONArray("data");
            if (data == null || data.isEmpty()){ throw new IllegalArgumentException("网关未返回模型列表（data 为空）"); }
            Set<String> registered = registeredIds(providerId, modelsOf);
            List<ProviderRemoteModelVo> result = buildCandidates(data, registered);
            result.sort(Comparator.comparing(ProviderRemoteModelVo::modelId));
            log.info("[Provider] 远程拉取模型列表成功: {} → {} 个模型", url, result.size());
            return result;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("网关响应不是有效的 OpenAI /v1/models 格式：" + trim(rootMessage(e)));
        }
    }

    private static Set<String> registeredIds(String providerId, Function<String, List<ModelInfo>> modelsOf) {
        Set<String> registered = new HashSet<>();
        if (providerId != null && !providerId.isBlank()) {
            for (ModelInfo mi : modelsOf.apply(providerId)){ registered.add(mi.getModelId()); }
        }
        return registered;
    }

    private static List<ProviderRemoteModelVo> buildCandidates(JSONArray data, Set<String> registered) {
        List<ProviderRemoteModelVo> result = new ArrayList<>();
        for (int i = 0; i < data.size(); i++) {
            String modelId = data.getJSONObject(i).getString("id");
            if (modelId == null || modelId.isBlank()){ continue; }
            result.add(candidate(modelId, registered.contains(modelId)));
        }
        return result;
    }

    private static ProviderRemoteModelVo candidate(String modelId, boolean registered) {
        String guessedType = ModelRegistryService.guessType(modelId);
        // 窗口/输出建议：候选导入时直接预填，前端不再维护一份模型族表
        return new ProviderRemoteModelVo(
                modelId,
                guessedType,
                ModelRegistryService.TYPE_VISION.equals(guessedType)
                        || ModelRegistryService.TYPE_OMNI.equals(guessedType)
                        || ModelRegistryService.guessVisionCapable(modelId),
                ModelProfileResolver.suggestedContextWindow(modelId),
                ModelProfileResolver.suggestedMaxOutput(modelId),
                registered);
    }

    private static String trim(String s) {
        if (s == null){ return ""; }
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }

    private static String rootMessage(Throwable e) {
        Throwable c = e;
        while (c.getCause() != null && c.getCause() != c){ c = c.getCause(); }
        return c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage();
    }
}
