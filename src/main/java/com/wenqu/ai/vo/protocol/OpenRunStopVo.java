package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** 停止运行结果（status 是停请求后的即时状态）。 */
@Schema(description = "停止运行结果（status 是停请求后的即时状态）。")
public record OpenRunStopVo(
        @Schema(description = "运行 ID")
        String runId,
        @Schema(description = "是否已停止")
        boolean stopped,
        @Schema(description = "状态")
        String status
) {
}
