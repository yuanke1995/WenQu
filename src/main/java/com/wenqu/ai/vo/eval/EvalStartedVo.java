package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 启动异步任务的通用结果（答案评测等）。 */
@Schema(description = "启动异步任务的通用结果")
public record EvalStartedVo(
        @Schema(description = "是否已成功启动")
        boolean started,
        @Schema(description = "本次异步运行 ID（供订阅状态流）")
        String runId) {
}
