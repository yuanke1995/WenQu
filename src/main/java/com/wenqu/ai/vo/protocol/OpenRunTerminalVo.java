package com.wenqu.ai.vo.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 运行详情（终态：带 output，不再带 answer 键）。 */
@Schema(description = "运行详情（终态：带 output，不再带 answer 键）。")
public record OpenRunTerminalVo(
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
        @Schema(description = "终态输出")
        Object output,
        @Schema(description = "请求 ID")
        String requestId,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "是否幂等命中")
        Boolean idempotent
) implements OpenRunView {
}
