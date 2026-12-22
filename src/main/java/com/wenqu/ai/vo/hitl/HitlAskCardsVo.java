package com.wenqu.ai.vo.hitl;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 待答提问卡列表包络。 */
@Schema(description = "待答提问卡列表（按创建时间升序，最多 10 张）")
public record HitlAskCardsVo(
        @Schema(description = "待答提问卡") List<HitlAskCardVo> items) {
}
