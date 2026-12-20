package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;

/** 回滚结果：应用的历史版本号 + 回滚后的智能体视图。 */
@Schema(description = "回滚结果（应用的历史版本号 + 回滚后的智能体）")
public record AgentRollbackVo(
        @Schema(description = "智能体 ID") String id,
        @Schema(description = "被应用的历史版本号") int appliedVersion,
        @Schema(description = "回滚后的智能体当前配置") AgentVo agent) {
}
