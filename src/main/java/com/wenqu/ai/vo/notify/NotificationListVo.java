package com.wenqu.ai.vo.notify;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 通知列表（游标式分页；{@code nextCursor} 没有更多时为 null 但键照出）。 */
@Schema(description = "通知列表（游标式分页）")
public record NotificationListVo(
        @Schema(description = "本页通知") List<NotificationRowVo> items,
        @Schema(description = "下一页游标（null=没有更多）") Long nextCursor,
        @Schema(description = "是否还有更多") boolean hasMore,
        @Schema(description = "符合筛选条件的总数") long total,
        @Schema(description = "未读总数") long unreadCount) {
}
