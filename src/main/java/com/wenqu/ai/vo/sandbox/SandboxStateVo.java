package com.wenqu.ai.vo.sandbox;

import io.swagger.v3.oas.annotations.media.Schema;

/** 沙盒可用状态。 */
@Schema(description = "沙盒可用状态")
public record SandboxStateVo(
        @Schema(description = "本会话沙盒当前是否可用") boolean available,
        @Schema(description = "沙盒内的用户数据根目录") String root) {
}
