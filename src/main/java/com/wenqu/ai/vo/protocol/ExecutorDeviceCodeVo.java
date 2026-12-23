package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 执行器换设备令牌响应：未授权时不含 token/executorId/uid。 */
@Schema(description = "执行器换设备令牌响应：未授权时不含 token/executorId/uid。")
public record ExecutorDeviceCodeVo(
        @Schema(description = "状态")
        String status,
        @Schema(description = "名称")
        String name,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "设备令牌")
        String token,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "执行器 ID")
        String executorId,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "用户 ID")
        String uid
) {
}
