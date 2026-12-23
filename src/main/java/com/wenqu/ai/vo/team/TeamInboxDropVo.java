package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 取消一条收件箱排队项的结果。 */
@Schema(description = "取消收件箱排队项结果")
public record TeamInboxDropVo(
        @Schema(description = "是否已取消（false=已不在排队、非本人或已处理）") boolean dropped) {
}
