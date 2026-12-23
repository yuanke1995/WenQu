package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** 执行器授权码待确认信息。 */
@Schema(description = "执行器授权码待确认信息。")
public record ExecutorDeviceInfoVo(
        @Schema(description = "用户码")
        String userCode,
        @Schema(description = "名称")
        String name,
        @Schema(description = "操作系统")
        String os,
        @Schema(description = "过期时间")
        long expiresAt,
        @Schema(description = "状态")
        String status
) {
}
