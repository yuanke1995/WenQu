package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 总览的智能体行。
 *
 * <p>键集合：{@code agentIcon/suite/caseCount} 即使为 null 也必须出现（原实现恒 put）；
 * {@code lastRun/deltaRate/runningRun} 只在有值时才出现（原实现按分支 put）。
 */
@Schema(description = "总览的智能体行（lastRun/deltaRate/runningRun 有值才出）")
public record AgentEvalSummaryRowVo(
        @Schema(description = "智能体 ID")
        String agentId,
        @Schema(description = "智能体名称")
        String agentName,
        @Schema(description = "图标（wenqu=品牌标 / emoji / 空=默认）")
        String agentIcon,
        @Schema(description = "是否内置「问渠」：1=是 0=否")
        Integer isBuiltin,
        @Schema(description = "当前版本号")
        int agentVersion,
        @Schema(description = "门禁状态")
        AgentEvalGateVo gate,
        @Schema(description = "套件摘要（未建为 null）")
        AgentEvalSuiteBriefVo suite,
        @Schema(description = "可运行用例数（未建套件为 null）")
        Integer caseCount,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "最近一次成功运行（无则省略）")
        AgentEvalRunBriefVo lastRun,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "相对上一次成功运行的通过率变化（不足两次运行则省略）")
        Double deltaRate,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "正在跑的运行进度（无则省略）")
        AgentEvalRunningVo runningRun) {
}
