package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 运行详情（非终态 / 无回放终帧时沿用 answer 字段）。 */
@Schema(description = "运行详情（非终态 / 无回放终帧时沿用 answer 字段）。")
public record OpenRunDetailVo(
        @Schema(description = "运行 ID")
        String runId,
        @Schema(description = "状态")
        String status,
        @Schema(description = "会话 ID")
        String sessionId,
        @Schema(description = "智能体 ID")
        String agentId,
        @Schema(description = "创建时间")
        String createdAt,
        @Schema(description = "结束时间")
        String finishedAt,
        @Schema(description = "错误码")
        String errorCode,
        @Schema(description = "错误信息")
        String errorMessage,
        @Schema(description = "回答正文")
        String answer,
        @Schema(description = "请求 ID")
        String requestId,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "是否幂等命中")
        Boolean idempotent
) implements OpenRunView {
}
