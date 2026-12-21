package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;

/** 删除智能体返回（只带 id）。 */
@Schema(description = "删除智能体返回（只带 id）")
public record AgentIdVo(@Schema(description = "被删除的智能体 ID")
String id) {
}
