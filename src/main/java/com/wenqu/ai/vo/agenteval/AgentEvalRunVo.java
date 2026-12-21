package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.AgentEvalRun;

import java.time.LocalDateTime;

/** 评测运行视图（全字段，与实体序列化一致）。 */
@Schema(description = "评测运行视图（全字段，与实体序列化一致）")
public record AgentEvalRunVo(
        @Schema(description = "运行 ID")
        String id,
        @Schema(description = "套件 ID")
        String suiteId,
        @Schema(description = "智能体 ID")
        String agentId,
        @Schema(description = "被测智能体版本号")
        Integer agentVersion,
        @Schema(description = "被测智能体配置修订号")
        Integer agentRevision,
        @Schema(description = "覆盖参数指纹")
        String overrideFingerprint,
        @Schema(description = "触发方式：manual=手动")
        String triggerKind,
        @Schema(description = "运行状态：running/succeeded/failed/cancelled/partial")
        String status,
        @Schema(description = "总题数")
        Integer total,
        @Schema(description = "通过题数")
        Integer passed,
        @Schema(description = "通过率（未结束为 null）")
        Double passRate,
        @Schema(description = "平均分（评判不可用为 null）")
        Double avgScore,
        @Schema(description = "单题平均耗时（毫秒）")
        Long avgLatencyMs,
        @Schema(description = "总消耗 tokens")
        Long totalTokens,
        @Schema(description = "作为基线的运行 ID")
        String baselineRunId,
        @Schema(description = "评判模型引用")
        String judgeModel,
        @Schema(description = "被测回答模型引用")
        String answerModel,
        @Schema(description = "本次运行的通过率门槛（快照，套件后续改动不影响历史）")
        Double thresholdRate,
        @Schema(description = "本次运行的单条通过分门槛（快照）")
        Double passScore,
        @Schema(description = "失败原因")
        String error,
        @Schema(description = "开始时刻")
        LocalDateTime startedAt,
        @Schema(description = "结束时刻")
        LocalDateTime finishedAt,
        @Schema(description = "触发人 uid")
        String createdBy,
        @Schema(description = "创建时间")
        LocalDateTime createTime) {

    public static AgentEvalRunVo from(AgentEvalRun r) {
        if (r == null){ return null; }
        return new AgentEvalRunVo(r.getId(), r.getSuiteId(), r.getAgentId(), r.getAgentVersion(),
                r.getAgentRevision(), r.getOverrideFingerprint(), r.getTriggerKind(), r.getStatus(),
                r.getTotal(), r.getPassed(), r.getPassRate(), r.getAvgScore(), r.getAvgLatencyMs(),
                r.getTotalTokens(), r.getBaselineRunId(), r.getJudgeModel(), r.getAnswerModel(),
                r.getThresholdRate(), r.getPassScore(), r.getError(), r.getStartedAt(), r.getFinishedAt(),
                r.getCreatedBy(), r.getCreateTime());
    }
}
