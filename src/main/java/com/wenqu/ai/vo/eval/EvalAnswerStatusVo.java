package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/** 答案级评测进度与最近报告（按分支省略）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "答案级评测进度与最近报告（按分支省略）")
public record EvalAnswerStatusVo(
        @Schema(description = "是否有答案评测正在运行")
        boolean running,
        @Schema(description = "当前进度（done/total；无运行中任务时不返回）")
        Map<String, Object> progress,
        @Schema(description = "最近一次报告（运行中为本次快照，已结束为上次结果；无报告时不返回）")
        Map<String, Object> report,
        @Schema(description = "历史报告清单（无历史时不返回）")
        List<Object> history) {
}
