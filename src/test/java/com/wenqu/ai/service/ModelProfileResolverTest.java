package com.wenqu.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.service.model.ModelProfileResolver;

/**
 * 登记建议（{@link ModelProfileResolver}）：只影响表单预填，不参与请求装配。
 *
 * <p>判据必须与 {@link ModelReasoningCatalog#reasoningDialectOf} 的方言表一致——
 * 这里钉住几个主力族的建议集合，避免有人另起一份模型名匹配表。
 */
class ModelProfileResolverTest {

    @Test
    @DisplayName("窗口/输出建议：主流族给 1M，DeepSeek 另给 384k 输出；未知族留空")
    void windowAndOutputHints() {
        assertThat(ModelProfileResolver.suggestedContextWindow("kimi-k3.1-pro")).isEqualTo(1_000_000);
        assertThat(ModelProfileResolver.suggestedContextWindow("qwen3.8-max")).isEqualTo(1_000_000);
        assertThat(ModelProfileResolver.suggestedContextWindow("some-local-model")).isNull();

        assertThat(ModelProfileResolver.suggestedMaxOutput("deepseek-v4")).isEqualTo(384_000);
        assertThat(ModelProfileResolver.suggestedMaxOutput("kimi-k3.1-pro")).isNull();
    }

    @Test
    @DisplayName("档位建议按方言：DeepSeek/Kimi 三档、OpenAI 三档、Qwen 四档、GLM 五档、未知为空")
    void reasoningLevelHintsFollowDialect() {
        assertThat(ModelProfileResolver.suggestedReasoningLevels("deepseek-v4")).containsExactly("low", "high", "max");
        assertThat(ModelProfileResolver.suggestedReasoningLevels("kimi-k3.1-pro"))
                .containsExactly("low", "high", "max");
        assertThat(ModelProfileResolver.suggestedReasoningLevels("gpt-5")).containsExactly("low", "medium", "high");
        assertThat(ModelProfileResolver.suggestedReasoningLevels("qwen3.8-max"))
                .containsExactly("low", "medium", "high", "max");
        assertThat(ModelProfileResolver.suggestedReasoningLevels("glm-5.4"))
                .containsExactly("low", "medium", "high", "xhigh", "max");
        assertThat(ModelProfileResolver.suggestedReasoningLevels("some-unknown-model")).isEmpty();
        assertThat(ModelProfileResolver.suggestedReasoningLevels(null)).isEmpty();
    }
}
