package com.wenqu.ai.vo.session;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 归档会话分页结果（个人设置「归档管理」）。 */
@Schema(description = "归档会话分页结果")
public record SessionArchivePageVo(
        @Schema(description = "本页归档会话（按归档时间倒序）") List<com.wenqu.ai.dto.SessionInfo> items,
        @Schema(description = "是否还有更多") boolean hasMore,
        @Schema(description = "下一页游标（offset；null=没有更多）") Integer nextCursor) {
}
