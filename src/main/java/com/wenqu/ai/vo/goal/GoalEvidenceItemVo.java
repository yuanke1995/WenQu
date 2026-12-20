package com.wenqu.ai.vo.goal;

import io.swagger.v3.oas.annotations.media.Schema;

/** 目标核验证据项。 */
@Schema(description = "目标核验证据项（模型自报，核验器按 kind 决定是否采信）")
public record GoalEvidenceItemVo(
        @Schema(description = "证据类型：command/test/artifact 等") String kind,
        @Schema(description = "证据引用（命令、测试名或产物路径）") String ref,
        @Schema(description = "补充说明") String note,
        @Schema(description = "命令/测试的退出码（模型自报）") Integer exitCode) {
}
