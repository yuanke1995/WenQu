package com.wenqu.ai.service.openai;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.retry.support.RetryTemplate;
import com.wenqu.ai.config.GatewayHttpClients;
import com.wenqu.ai.service.model.ModelRegistryService;
import io.micrometer.observation.ObservationRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * 按路由指纹缓存并构建 OpenAI 兼容客户端（OpenAiChatModel）。
 */
@Slf4j
public final class OpenAiClientPool {

    /** 配置为空时与 Spring AI 默认一致的兜底网关地址 */
    private static final String DEFAULT_BASE_URL = "https://api.openai.com";

    /** 容器存在则复用（与自动配置构建的 ChatModel 行为一致），缺失时用 builder 内部默认值 */
    private final RetryTemplate retryTemplate;
    private final ObservationRegistry observationRegistry;

    /** 客户端缓存：指纹（归一化 baseUrl|path|apiKey）→ 实例（供应商数量级，无需淘汰） */
    private final Map<String, OpenAiChatModel> delegates = new ConcurrentHashMap<>();

    OpenAiClientPool(ObjectProvider<RetryTemplate> retryTemplate,
                     ObjectProvider<ObservationRegistry> observationRegistry) {
        this.retryTemplate = retryTemplate.getIfAvailable();
        this.observationRegistry = observationRegistry.getIfAvailable();
    }

    /** 按路由指纹取客户端（缓存命中复用；未命中构建并缓存，本地构建无网络开销） */
    OpenAiChatModel current(ModelRegistryService.ModelRoute route) {
        String key = route.chatFingerprint();
        OpenAiChatModel m = delegates.get(key);
        if (m != null) {
            return m;
        }
        synchronized (this) {
            m = delegates.get(key);
            if (m != null) {
                return m;
            }
            String[] np = OpenAiRouteNormalizer.normalize(route.baseUrl(), route.completionsPath(),
                    OpenAiRouteNormalizer.DEFAULT_COMPLETIONS_PATH, "/chat/completions");
            m = build(np[0], np[1], route.apiKey());
            delegates.put(key, m);
            return m;
        }
    }

    /** baseUrl/path 需已归一化（normalize） */
    private OpenAiChatModel build(String baseUrl, String completionsPath, String apiKey) {
        OpenAiApi.Builder apiBuilder = OpenAiApi.builder()
                .baseUrl(baseUrl.isEmpty() ? DEFAULT_BASE_URL : baseUrl)
                .apiKey(apiKey)
                // 归一化后 path 恒非空（含默认值），显式设置等价 Spring AI 默认行为；
                // GLM(/v4)、方舟(/v3)、千帆(/v2) 等非 /v1 网关由此支持热切换
                .completionsPath(completionsPath)
                // 网关共享 HTTP 客户端（连接超时/读超时/流式路径说明见 GatewayHttpClients）：
                // 默认降级实例无任何超时，网关挂起时调用线程无限等待
                .webClientBuilder(GatewayHttpClients.webClientBuilder())
                .restClientBuilder(GatewayHttpClients.restClientBuilder());
        OpenAiChatModel.Builder builder = OpenAiChatModel.builder()
                .openAiApi(apiBuilder.build())
                // 空 default options：模型名等均由 per-request options 提供（ChatService 三处调用均已显式传入）
                .defaultOptions(OpenAiChatOptions.builder().build());
        if (retryTemplate != null) {
            builder.retryTemplate(retryTemplate);
        }
        if (observationRegistry != null) {
            builder.observationRegistry(observationRegistry);
        }
        log.info("[ChatModel] LLM 客户端已构建: baseUrl={}, completionsPath={}, apiKey={}",
                baseUrl.isEmpty() ? DEFAULT_BASE_URL : baseUrl,
                completionsPath.isBlank() ? "/v1/chat/completions" : completionsPath,
                mask(apiKey));
        return builder.build();
    }

    /** 日志脱敏：仅显示末 4 位 */
    private static String mask(String key) {
        if (key == null || key.length() <= 8) {
            return key == null || key.isEmpty() ? "(空)" : "****";
        }
        return "****" + key.substring(key.length() - 4);
    }
}
