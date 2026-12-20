package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 开启分享后的返回（只含前端生成链接所需字段）。 */
@Schema(description = "开启分享后的返回")
public record SessionShareEnabledVo(
        @Schema(description = "是否已开启（恒为 true）") boolean enabled,
        @Schema(description = "新生成的分享令牌（旧令牌立即失效）") String token) {
}
