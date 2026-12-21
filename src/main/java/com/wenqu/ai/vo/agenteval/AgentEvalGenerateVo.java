package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 从会话采样生成用例结果。 */
@Schema(description = "从会话采样生成用例结果")
public record AgentEvalGenerateVo(
        @Schema(description = "新增用例数")
        int added,
        @Schema(description = "请求采样条数")
        int requested,
        @Schema(description = "生成后的用例总数")
        int caseCount) {
}
