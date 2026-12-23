package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** 运行中插话结果。 */
@Schema(description = "运行中插话结果。")
public record OpenRunSteerVo(
        @Schema(description = "运行 ID")
        String runId,
        @Schema(description = "是否受理")
        boolean accepted,
        @Schema(description = "消息 ID")
        String messageId
) {
}
