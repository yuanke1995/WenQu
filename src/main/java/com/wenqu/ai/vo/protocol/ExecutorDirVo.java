package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** 执行器目录浏览条目（只含目录）。 */
@Schema(description = "执行器目录浏览条目（只含目录）。")
public record ExecutorDirVo(
        @Schema(description = "路径")
        Object path,
        @Schema(description = "名称")
        Object name
) {
}
