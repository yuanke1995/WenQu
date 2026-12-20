package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 切换团队开关的结果。 */
@Schema(description = "切换团队开关后的状态回显")
public record TeamToggleVo(
        @Schema(description = "会话 ID（团队根会话）") String sessionId,
        @Schema(description = "切换后的开关状态") boolean enabled) {
}
