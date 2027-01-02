package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 会话是否开启团队。 */
@Schema(description = "会话的团队开关状态")
public record TeamEnabledVo(
        @Schema(description = "是否已开启团队协作") boolean enabled) {
}
