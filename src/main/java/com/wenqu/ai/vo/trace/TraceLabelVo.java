package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

/** 标注并回流评测集的结果。 */
@Schema(description = "标注并回流评测集的结果")
public record TraceLabelVo(
        @Schema(description = "是否已标注（恒为 true）") boolean labeled,
        @Schema(description = "回流评测集的返回（用例与参数组标识）") Object eval) {
}
