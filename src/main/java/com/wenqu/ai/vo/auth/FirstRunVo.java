package com.wenqu.ai.vo.auth;

import io.swagger.v3.oas.annotations.media.Schema;

/** 首次运行探测。 */
@Schema(description = "首次运行探测")
public record FirstRunVo(
        @Schema(description = "是否需要初始化管理员（true=还没有任何管理员）") boolean needsInitialize) {
}
