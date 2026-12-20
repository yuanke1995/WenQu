package com.wenqu.ai.vo.agent;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 智能体配置页「跟随默认」背后的当前生效默认值。 */
public record AgentConfigDefaultsVo(
        @JsonProperty("agent.maxToolSteps") String agentMaxToolSteps,
        @JsonProperty("tool.enabled") String toolEnabled,
        @JsonProperty("webSearch.enabled") String webSearchEnabled) {
}
