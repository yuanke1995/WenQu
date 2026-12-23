package com.wenqu.ai.vo.protocol;

/** /v1/me 限流配置视图。 */
public record OpenApiMeLimitsVo(
        boolean enabled,
        int windowSeconds,
        int chatPerMinute,
        int embeddingPerMinute,
        String note) {
}
