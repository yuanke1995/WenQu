package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;

/** 设为默认智能体返回。 */
@Schema(description = "设为默认智能体返回")
public record AgentSetDefaultVo(
        @Schema(description = "智能体 ID") String id,
        @Schema(description = "恒为 1（已设为默认）") int isDefault) {
}
