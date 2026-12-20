package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 待批准工具卡列表包络。 */
@Schema(description = "待批准工具卡列表（按创建时间升序，最多 5 张）")
public record HitlToolApprovalsVo(
        @Schema(description = "待批准工具卡") List<HitlToolApprovalVo> items) {
}
