package com.wenqu.ai.vo.protocol;

import java.util.List;

/** GET /api/ai/v1/me 自检响应。 */
public record OpenApiMeVo(
        String key,
        String keyPrefix,
        List<String> scopes,
        String actAs,
        String actAsBinding,
        String actAsNote,
        String expiresAt,
        OpenApiMeLimitsVo limits,
        OpenApiMeUsageVo usage30d,
        String contract) {
}
