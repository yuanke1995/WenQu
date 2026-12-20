package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 两次运行对比结果。 */
@Schema(description = "两次运行对比结果")
public record AgentEvalCompareVo(
        @Schema(description = "A 运行")
        AgentEvalRunVo runA,
        @Schema(description = "B 运行")
        AgentEvalRunVo runB,
        @Schema(description = "两端指标对照")
        AgentEvalCompareMetricsVo metrics,
        @Schema(description = "逐用例对比（按分差升序，掉分最多的在前）")
        List<AgentEvalCompareRowVo> rows,
        @Schema(description = "变化计数")
        AgentEvalCompareCountsVo counts,
        @Schema(description = "一句话结论（是否建议直接发布）")
        String conclusion) {
}
