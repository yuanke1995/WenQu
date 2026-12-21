package com.wenqu.ai.service.openai;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import com.wenqu.ai.model.ModelInfo;
import com.wenqu.ai.service.model.ModelRegistryService;

/**
 * Prompt 适配：模型名提取、模型引用改写、登记 max_tokens 注入、中断估算输入文本。
 */
public final class OpenAiPromptSupport {

    private OpenAiPromptSupport() {
    }

    static ChatOptions defaultOptions() {
        // 空 default options：模型名等均由 per-request options 提供（无请求上下文，不做路由解析）
        return OpenAiChatOptions.builder().build();
    }

    /** 请求模型名（options.model，可能为引用/遗留名/null） */
    static String modelOf(Prompt prompt) {
        return prompt.getOptions() instanceof OpenAiChatOptions o ? o.getModel() : null;
    }

    /** 引用 → 裸模型名：引用前缀（providerId/）不透传给网关；遗留名原样 */
    static Prompt rewriteModel(Prompt prompt, ModelRegistryService.ModelRoute route) {
        if (prompt.getOptions() instanceof OpenAiChatOptions o && o.getModel() != null) {
            OpenAiChatOptions copy = OpenAiChatOptions.fromOptions(o);
            copy.setModel(route.modelId());
            return new Prompt(prompt.getInstructions(), copy);
        }
        return prompt;
    }

    /**
     * 按模型登记值补 max_tokens（请求未显式设置时）：登记为空/非正=不下发。
     * 显式 per-request 的 maxTokens 永远赢；供应商级 delegate 缓存是多个模型共享的，
     * 所以只能按请求注入、不能进 defaultOptions。
     */
    static Prompt withRegisteredMaxTokens(ModelRegistryService registry, Prompt prompt, String modelRef) {
        if (!(prompt.getOptions() instanceof OpenAiChatOptions o) || o.getMaxTokens() != null) {
            return prompt;
        }
        ModelInfo mi = registry.modelInfoOf(modelRef);
        Integer max = mi == null ? null : mi.getMaxOutput();
        if (max == null || max <= 0){ return prompt; }
        OpenAiChatOptions copy = OpenAiChatOptions.fromOptions(o);
        copy.setMaxTokens(max);
        return new Prompt(prompt.getInstructions(), copy);
    }

    /**
     * 中断轮的输入侧估算文本：全部消息正文 + options 里随请求下发的工具/MCP schema——
     * 供应商按「实际收到的东西」计费，schema 不在消息里但同样占 prompt token，必须计入。
     * chat template 开销不在其中（估算略保守）；仅用于 usage 未达时的估算入账，非精确口径。
     */
    static String requestText(Prompt prompt) {
        StringBuilder sb = new StringBuilder();
        for (Message m : prompt.getInstructions()) {
            if (m.getText() != null) {
                sb.append(m.getText()).append('\n');
            }
        }
        if (prompt.getOptions() instanceof OpenAiChatOptions o && o.getToolCallbacks() != null) {
            for (ToolCallback cb : o.getToolCallbacks()) {
                try {
                    var def = cb.getToolDefinition();
                    if (def != null) {
                        sb.append(def.name()).append('\n').append(def.description())
                                .append('\n').append(def.inputSchema()).append('\n');
                    }
                } catch (Exception ignored) {
                    // 单个工具定义取不到就跳过（估算容错，不影响记账主流程）
                }
            }
        }
        return sb.toString();
    }
}
