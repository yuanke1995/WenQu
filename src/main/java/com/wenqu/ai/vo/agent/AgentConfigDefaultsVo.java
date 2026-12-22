package com.wenqu.ai.vo.agent;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/** 智能体配置页「跟随默认」背后的当前生效默认值。 */
@Schema(description = "智能体配置页「跟随默认」背后的当前生效默认值")
public record AgentConfigDefaultsVo(
        @Schema(description = "单轮工具步数默认上限（字符串形态，空=不限制）")
        @JsonProperty("agent.maxToolSteps") String agentMaxToolSteps,
        @Schema(description = "工具总闸默认值（true/false）")
        @JsonProperty("tool.enabled") String toolEnabled,
        @Schema(description = "联网搜索默认开关（true/false）")
        @JsonProperty("webSearch.enabled") String webSearchEnabled) {
}
