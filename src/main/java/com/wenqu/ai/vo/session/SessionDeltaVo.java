package com.wenqu.ai.vo.session;

import java.util.List;
import java.util.Map;
import com.wenqu.ai.dto.SessionInfo;
import io.swagger.v3.oas.annotations.media.Schema;

/** 回前台增量对齐：只返回变更/移除的会话与各工作区计数，避免整表重拉。 */
@Schema(description = "会话列表增量同步结果")
public record SessionDeltaVo(
        @Schema(description = "服务器当前时间戳（下次 since 回传）") long serverTime,
        @Schema(description = "自 since 起新增/变更的活动会话") List<SessionInfo> changed,
        @Schema(description = "自 since 起被删除/归档/移出主列表的会话 id") List<String> removed,
        @Schema(description = "各工作区活动会话数（键 __nospace__ 或 workspaceId）") Map<String, Long> spaceCounts,
        @Schema(description = "增量过大或缺少游标时为 true，调用方应改用整表刷新") boolean truncated) {
}
