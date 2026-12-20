package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 会话对外分享状态。 */
@Schema(description = "会话对外分享状态（只读链接）")
public record SessionShareVo(
        @Schema(description = "是否正在分享") boolean enabled,
        @Schema(description = "分享令牌（未分享为空串；令牌即凭据）") String token,
        @Schema(description = "累计访问次数") int visitCount,
        @Schema(description = "最近一次访问时刻（从未访问为 null）") LocalDateTime lastVisitAt) {
}
