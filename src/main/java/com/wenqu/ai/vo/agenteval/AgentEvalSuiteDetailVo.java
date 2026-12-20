package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/** 套件与用例视图（无套件时 suite=null）。 */
@Schema(description = "套件与用例视图（无套件时 suite=null）")
public record AgentEvalSuiteDetailVo(
        @Schema(description = "套件设置（未建为 null）")
        AgentEvalSuiteVo suite,
        @Schema(description = "用例清单")
        List<AgentEvalCaseVo> cases,
        @Schema(description = "用例数")
        int caseCount,
        @Schema(description = "期望引用 ID → 标题对照")
        Map<String, String> refTitles) {
}
