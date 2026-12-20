package com.wenqu.ai.vo.sandbox;

import io.swagger.v3.oas.annotations.media.Schema;

/** 沙盒不可用（列目录降级返回）。 */
@Schema(description = "沙盒不可用")
public record SandboxAvailableVo(
        @Schema(description = "是否可用（恒为 false）") boolean available) {
}
