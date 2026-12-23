package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** 执行器原生目录选择结果。 */
@Schema(description = "执行器原生目录选择结果。")
public record ExecutorPickDirVo(
        @Schema(description = "路径")
        Object path
) {
}
