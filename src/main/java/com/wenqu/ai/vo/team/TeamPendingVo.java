package com.wenqu.ai.vo.team;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 团队待确认聚合：根会话下所有成员挂起的工具审批。 */
@Schema(description = "团队待确认聚合")
public record TeamPendingVo(
        @Schema(description = "待确认项列表") List<TeamPendingItemVo> items) {
}
