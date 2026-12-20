package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 总览「最近回归」行：运行摘要 + 智能体名。 */
@Schema(description = "总览「最近回归」行（运行摘要 + 智能体名）")
public record AgentEvalRecentRunVo(
        @Schema(description = "运行 ID")
        String id,
        @Schema(description = "运行状态")
        String status,
        @Schema(description = "通过率")
        Double passRate,
        @Schema(description = "通过题数")
        Integer passed,
        @Schema(description = "总题数")
        Integer total,
        @Schema(description = "平均分（评判不可用为 null）")
        Double avgScore,
        @Schema(description = "单题平均耗时（毫秒）")
        Long avgLatencyMs,
        @Schema(description = "被测智能体版本号")
        Integer agentVersion,
        @Schema(description = "被测智能体配置修订号")
        Integer agentRevision,
        @Schema(description = "覆盖参数指纹")
        String overrideFingerprint,
        @Schema(description = "触发方式")
        String trigger,
        @Schema(description = "开始时刻")
        LocalDateTime startedAt,
        @Schema(description = "结束时刻")
        LocalDateTime finishedAt,
        @Schema(description = "智能体名称")
        String agentName) {
}
