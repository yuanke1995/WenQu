package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

/** 忽略样本的结果。 */
@Schema(description = "忽略样本的结果")
public record TraceDismissVo(
        @Schema(description = "是否已忽略（恒为 true）") boolean dismissed) {
}
