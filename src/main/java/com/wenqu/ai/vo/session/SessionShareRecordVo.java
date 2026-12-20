package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 我的会话分享记录（列表行）。 */
@Schema(description = "会话分享记录")
public record SessionShareRecordVo(
        @Schema(description = "会话 ID") String sessionId,
        @Schema(description = "会话标题（会话已删除时用分享时的标题快照；都为空则显示「（无标题会话）」）") String title,
        @Schema(description = "分享令牌（令牌即访问凭据）") String token,
        @Schema(description = "链接是否生效中（悬空记录恒为 false）") boolean enabled,
        @Schema(description = "会话是否已不存在（悬空记录）") boolean orphaned,
        @Schema(description = "累计访问次数") int visitCount,
        @Schema(description = "最近一次访问时刻（从未访问为 null）") LocalDateTime lastVisitAt,
        @Schema(description = "记录创建时间") LocalDateTime createTime,
        @Schema(description = "记录更新时间") LocalDateTime updateTime) {
}
