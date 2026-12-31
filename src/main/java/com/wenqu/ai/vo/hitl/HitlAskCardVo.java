package com.wenqu.ai.vo.hitl;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 待答提问卡。 */
@Schema(description = "待答提问卡（刷新/换设备后重建用）")
public record HitlAskCardVo(
        @Schema(description = "提问 ID（作答时回传）") String askId,
        @Schema(description = "归属轮次 ID（空串=补列前的存量）") String turnId,
        @Schema(description = "题目列表") List<HitlAskQuestionVo> questions,
        @Schema(description = "创建时刻（毫秒时间戳）") long createdAt,
        @Schema(description = "前台等待已结束但问题仍可答（历史状态，新流程不再产生）") boolean continued,
        @Schema(description = "是否可作答（PENDING 卡片持久可恢复）") boolean live) {
}
