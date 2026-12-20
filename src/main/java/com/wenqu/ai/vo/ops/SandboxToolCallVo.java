package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;

/** 沙盒脚本回调一次工具的结果。 */
@Schema(description = "沙盒脚本回调工具的结果")
public record SandboxToolCallVo(
        @Schema(description = "是否调用成功（被守卫挡下/工具不在名册都为 false）") boolean ok,
        @Schema(description = "工具输出（失败为空串）") String output,
        @Schema(description = "失败原因（成功为空串）") String error) {
}
