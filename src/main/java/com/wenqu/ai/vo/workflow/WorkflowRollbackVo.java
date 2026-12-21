package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;

/** 回滚结果（回滚=以历史版本 DSL 再发一版）。 */
@Schema(description = "回滚结果（回滚=以历史版本 DSL 再发一版）")
public record WorkflowRollbackVo(
        @Schema(description = "工作流 ID")
        String id,
        @Schema(description = "本次新发布的版本号（递增，不改写历史）")
        int version,
        @Schema(description = "回滚所依据的历史版本号")
        int rolledBackTo) {
}
