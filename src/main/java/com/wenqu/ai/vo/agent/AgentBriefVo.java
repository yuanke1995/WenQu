package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;

/** 可读助手 id + 名称（「本轮咨询了谁」徽标用，含子智能体）。 */
@Schema(description = "可读助手 id + 名称（咨询徽标用）")
public record AgentBriefVo(
        @Schema(description = "智能体 ID") String id,
        @Schema(description = "智能体名称") String name) {
}
