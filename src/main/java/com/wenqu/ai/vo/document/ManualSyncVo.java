package com.wenqu.ai.vo.document;

import io.swagger.v3.oas.annotations.media.Schema;

/** 官方手册同步结果。 */
@Schema(description = "官方手册同步结果（accepted=false 时只有 accepted/reason）")
public record ManualSyncVo(
        @Schema(description = "是否受理本次同步（false=已有同步在跑）") boolean accepted,
        @Schema(description = "未受理原因（受理时为空）") String reason,
        @Schema(description = "本次新增篇目数") Integer added,
        @Schema(description = "本次重建篇目数") Integer rebuilt,
        @Schema(description = "指纹未变、原样保留的篇目数") Integer kept,
        @Schema(description = "同步失败的篇目数") Integer failed,
        @Schema(description = "本次移除的过期篇目数") Integer removed,
        @Schema(description = "同步总耗时（毫秒）") Long costMs) {
}
