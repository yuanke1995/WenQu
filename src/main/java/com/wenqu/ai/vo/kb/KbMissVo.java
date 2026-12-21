package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 未命中记录写入结果。 */
@Schema(description = "未命中记录写入结果")
public record KbMissVo(
        @Schema(description = "反馈记录 ID")
        String id) {
}
