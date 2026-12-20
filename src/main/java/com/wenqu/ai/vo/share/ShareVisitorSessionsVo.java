package com.wenqu.ai.vo.share;

import com.wenqu.ai.dto.SessionInfo;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 游客在该分享下的历史会话列表。 */
@Schema(description = "游客在该分享下的历史会话列表")
public record ShareVisitorSessionsVo(
        @Schema(description = "会话列表（按更新时间倒序，最多 50 条）") List<SessionInfo> items) {
}
