package com.wenqu.ai.service.openai;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.service.model.ModelQuotaService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.ops.UsageLedgerService;
import io.micrometer.observation.ObservationRegistry;
import reactor.core.publisher.Flux;

/**
 * 动态 OpenAI 兼容 ChatModel（多供应商路由）：模型引用感知的客户端路由器。
 * <p>
 * - 请求 options.model 为模型引用（{@code {providerId}/{modelId}}）时，经
 *   {@link ModelRegistryService#chatRoute} 解析出对应供应商网关（baseUrl/apiKey/completionsPath），
 *   按「归一化 baseUrl|path|apiKey」指纹缓存并委派对应 {@link OpenAiChatModel} 实例；
 *   下发前把 options.model 改写为裸模型名（引用前缀不透传给网关）
 * - <b>无兜底</b>：模型值缺失 / 非引用 / 供应商不存在 → fail-loud 抛出，
 *   由问答入口/调用方的「选择模型」引导兜住
 * - 网关地址/密钥变更（供应商管理保存）后指纹变化 → 自动构建新客户端，旧实例由缓存淘汰
 * - 供应商变更经由 Redis 广播 reload / 周期兜底 reload 刷新，下一次请求自动感知
 * - 替换 Spring AI 自动配置的单例 ChatModel：ChatService 注入基于本类的 ChatClient（DynamicChatClientConfig）
 *
 * @author yuanke
 */
@Component
public class DynamicOpenAiChatModel implements ChatModel {

    /** Spring AI 默认补全路径（与 OpenAiApi 默认一致） */
    public static final String DEFAULT_COMPLETIONS_PATH = OpenAiRouteNormalizer.DEFAULT_COMPLETIONS_PATH;

    private final ModelRegistryService registry;
    private final OpenAiClientPool clientPool;
    private final ChatUsageRecorder usageRecorder;
    private final ChatQuotaEnforcer quotaEnforcer;

    public DynamicOpenAiChatModel(ModelRegistryService registry, Environment environment,
                                  UsageLedgerService usageLedger,
                                  ModelQuotaService quotaService,
                                  ObjectProvider<RetryTemplate> retryTemplate,
                                  ObjectProvider<ObservationRegistry> observationRegistry) {
        this.registry = registry;
        this.clientPool = new OpenAiClientPool(retryTemplate, observationRegistry);
        this.quotaEnforcer = new ChatQuotaEnforcer(registry, quotaService);
        this.usageRecorder = new ChatUsageRecorder(usageLedger, quotaService, quotaEnforcer);
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        ModelRegistryService.ModelRoute route = requireRoute(prompt);
        String modelRef = OpenAiPromptSupport.modelOf(prompt);
        ChatResponse resp;
        try {
            resp = clientPool.current(route).call(OpenAiPromptSupport.rewriteModel(
                    OpenAiPromptSupport.withRegisteredMaxTokens(registry, prompt, modelRef), route));
        } catch (Exception e) {
            throw quotaEnforcer.quotaAware(e, route, modelRef);
        }
        usageRecorder.recordCall(route, modelRef, resp);
        return resp;
    }

    /**
     * 必须覆写：接口 default 实现抛 UnsupportedOperationException（不支持流式）。
     * <p>
     * 逐轮累加 usage 后于链路终止（含取消/报错）时统一记一行：工具调用循环里每一轮都是
     * 一次真实请求，网关也按轮计费，账必须累加而不是只记某一轮。
     */
    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        ModelRegistryService.ModelRoute route = requireRoute(prompt);
        String modelRef = OpenAiPromptSupport.modelOf(prompt);
        Prompt rewritten = OpenAiPromptSupport.rewriteModel(
                OpenAiPromptSupport.withRegisteredMaxTokens(registry, prompt, modelRef), route);
        OpenAiChatModel delegate = clientPool.current(route);
        return usageRecorder.wrapStream(() -> delegate.stream(rewritten), rewritten, modelRef, route);
    }

    @Override
    public ChatOptions getDefaultOptions() {
        // 空 default options：模型名等均由 per-request options 提供（无请求上下文，不做路由解析）
        return OpenAiPromptSupport.defaultOptions();
    }

    /** 解析请求模型路由；未设置 / 非引用 / 供应商不存在一律 fail-loud（无全局网关兜底） */
    private ModelRegistryService.ModelRoute requireRoute(Prompt prompt) {
        String model = OpenAiPromptSupport.modelOf(prompt);
        ModelRegistryService.ModelRoute route = registry.chatRoute(model);
        if (route == null) {
            throw new BizException(
                    "聊天模型未配置或引用无效（" + (model == null || model.isBlank() ? "未选择模型" : model)
                            + "）：请在对话页模型选择器或个人设置中选择可用模型");
        }
        return route;
    }

    /**
     * 网关地址与补全路径归一化：兼容三种主流填写习惯（覆盖主流国产模型 OpenAI 兼容端点）。
     * 仅当 path 未显式配置（空或等于默认值）时对 baseUrl 智能处理：
     * 1) 完整端点粘贴（以 tail 结尾，如 /chat/completions、/embeddings）→ 剥掉尾部；
     * 2) OpenAI SDK 风格版本段尾缀（…/v1、…/compatible-mode/v1、智谱 …/v4、方舟 …/v3、千帆 …/v2）
     *    → 版本段移入 path（根地址+默认path 的拼接结果不变，无损容错）；
     * 显式配置 path 时仅去 baseUrl 尾部斜杠（完全尊重用户拼接结果）。
     * 例：https://open.bigmodel.cn/api/paas/v4 + 默认path → …/api/paas + /v4/chat/completions。
     * chat 与 embedding 共用（DynamicEmbeddingModel/ModelRegistryService 亦调用）。
     */
    public static String[] normalize(String baseUrl, String completionsPath, String defaultPath, String tail) {
        return OpenAiRouteNormalizer.normalize(baseUrl, completionsPath, defaultPath, tail);
    }
}
