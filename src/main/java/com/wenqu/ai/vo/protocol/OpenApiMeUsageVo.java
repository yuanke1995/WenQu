package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;

/** /v1/me 近 30 天用量视图：成功带 calls/tokens，失败带 reason。 */
public record OpenApiMeUsageVo(
        boolean available,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long calls,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long tokens,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reason) {
}
