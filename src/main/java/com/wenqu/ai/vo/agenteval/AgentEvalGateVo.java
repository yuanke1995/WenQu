package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * 门禁状态（五态 + 上下文；gateCheck 时追加 changes）。
 *
 * <p>键集合随状态变化（原实现按分支逐项 put）：除 {@code thresholdRate} 外一律
 * {@code NON_NULL}——该键即使为 null 也必须出现（未建套件时前端据它判断「有没有门槛」）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "门禁状态（五态 + 上下文；保存前检查时追加 changes）")
public record AgentEvalGateVo(
        @Schema(description = "是否已建评测套件")
        boolean hasSuite,
        @JsonInclude(JsonInclude.Include.ALWAYS)
        @Schema(description = "通过率门槛百分比（未建套件为 null）")
        Double thresholdRate,
        @Schema(description = "智能体当前版本号")
        int agentVersion,
        @Schema(description = "门禁状态：none=未建套件 unevaluated=未评测 changed=有变更未评测 running=评测中 pass=通过 below=低于门槛")
        String gate,
        @Schema(description = "可运行用例数（未建套件时不返回）")
        Integer caseCount,
        @Schema(description = "最近一次成功运行摘要（无则省略）")
        AgentEvalRunBriefVo lastRun,
        @Schema(description = "正在跑的运行进度（无则省略）")
        AgentEvalRunningVo runningRun,
        @Schema(description = "是否存在零分用例（低于门槛时为 false 表示是达标率不足而非硬伤）")
        Boolean severe,
        @Schema(description = "本次保存的字段级变更（仅保存前检查返回）")
        List<Map<String, Object>> changes) {
}
