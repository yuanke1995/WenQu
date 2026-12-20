package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;

/** 可委派的子智能体候选（配置页勾选用）。 */
@Schema(description = "可委派的子智能体候选（配置页勾选用）")
public record AgentSubAgentVo(
        @Schema(description = "子智能体 ID") String id,
        @Schema(description = "子智能体名称") String name,
        @Schema(description = "描述（说明它擅长什么，供主智能体判断该派给谁）") String description) {
}
