package com.wenqu.ai.vo.team;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 团队收件箱队列投影（根会话下全部成员 + lead 的待处理与最近已读）。 */
@Schema(description = "团队收件箱队列投影")
public record TeamInboxVo(
        @Schema(description = "根会话 ID") String rootId,
        @Schema(description = "排队中的总条数（全部目标）") int queued,
        @Schema(description = "队列项列表：QUEUED 在前，最近 APPLIED 在后") List<TeamInboxItemVo> items) {
}
