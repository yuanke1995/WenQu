package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** /v1/me 近 30 天用量视图：成功带 calls/tokens，失败带 reason。 */
@Schema(description = "/v1/me 近 30 天用量视图：成功带 calls/tokens，失败带 reason。")
public record OpenApiMeUsageVo(
        @Schema(description = "是否可用")
        boolean available,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "调用次数")
        Long calls,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "token 数")
        Long tokens,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "原因")
        String reason
) {
}
