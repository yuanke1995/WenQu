package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 引用反馈写入结果。 */
@Schema(description = "引用反馈写入结果")
public record KbFeedbackVo(
        @Schema(description = "反馈记录 ID")
        String id,
        @Schema(description = "评价：1=有用 0=没用")
        int useful) {
}
