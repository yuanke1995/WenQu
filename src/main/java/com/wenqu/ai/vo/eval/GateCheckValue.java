package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 一项门禁判定结果：本次值/基线值/变化/阈值/是否越界。 */
@Schema(description = "门禁判定结果")
public record GateCheckValue(
        @Schema(description = "指标 key") String key,
        @Schema(description = "展示名") String label,
        @Schema(description = "本次值") double current,
        @Schema(description = "基线值") double baseline,
        @Schema(description = "变化量") double delta,
        @Schema(description = "阈值") double threshold,
        @Schema(description = "是否越界") boolean breach) {
}
