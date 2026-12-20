package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 待答提问卡。 */
@Schema(description = "待答提问卡（刷新/换设备后重建用）")
public record HitlAskCardVo(
        @Schema(description = "提问 ID（作答时回传）") String askId,
        @Schema(description = "归属轮次 ID（空串=补列前的存量）") String turnId,
        @Schema(description = "题目列表") List<HitlAskQuestionVo> questions,
        @Schema(description = "等待窗口（毫秒）") long timeoutMs,
        @Schema(description = "剩余等待时间（毫秒；continued=true 时为 0）") long remainingMs,
        @Schema(description = "创建时刻（毫秒时间戳）") long createdAt,
        @Schema(description = "是否已过等待窗口（true=不再当作可答卡片重建）") boolean expired,
        @Schema(description = "前台等待已结束但问题仍可答（答案作为用户消息送达）") boolean continued,
        @Schema(description = "是否还有人接这次作答（false=答案无处可送）") boolean live) {
}
