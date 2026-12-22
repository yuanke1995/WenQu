package com.wenqu.ai.vo.share;

import java.util.List;
import com.wenqu.ai.dto.SessionInfo;
import io.swagger.v3.oas.annotations.media.Schema;

/** 游客在该分享下的历史会话列表。 */
@Schema(description = "游客在该分享下的历史会话列表")
public record ShareVisitorSessionsVo(
        @Schema(description = "会话列表（按更新时间倒序，最多 50 条）") List<SessionInfo> items) {
}
