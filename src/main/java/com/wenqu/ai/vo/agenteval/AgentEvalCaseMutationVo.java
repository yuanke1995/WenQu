package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 用例批量维护结果。 */
@Schema(description = "用例批量维护结果")
public record AgentEvalCaseMutationVo(
        @Schema(description = "新增条数")
        int added,
        @Schema(description = "更新条数")
        int updated,
        @Schema(description = "删除条数")
        int deleted,
        @Schema(description = "维护后的用例总数")
        int caseCount) {
}
