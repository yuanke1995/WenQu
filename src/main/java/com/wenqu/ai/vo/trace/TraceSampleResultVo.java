package com.wenqu.ai.vo.trace;

import io.swagger.v3.oas.annotations.media.Schema;

/** 立即采样一次的结果（近 24 小时的入池条数）。 */
@Schema(description = "立即采样一次的结果")
public record TraceSampleResultVo(
        @Schema(description = "差评来源入池条数") int bad,
        @Schema(description = "无引用来源入池条数") int nohit,
        @Schema(description = "随机来源入池条数") int random,
        @Schema(description = "本次入池合计") int total) {
}
