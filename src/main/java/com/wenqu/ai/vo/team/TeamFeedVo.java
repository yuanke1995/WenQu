package com.wenqu.ai.vo.team;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 团队动态时间轴：最近消息与任务事件按时间倒序合并。 */
@Schema(description = "团队动态时间轴")
public record TeamFeedVo(
        @Schema(description = "动态条目（时间倒序）") List<TeamFeedItemVo> items) {
}
