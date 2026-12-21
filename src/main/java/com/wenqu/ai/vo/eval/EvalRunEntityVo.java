package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.RetrievalEvalRun;

import java.time.LocalDateTime;

/** 运行实体视图（详情内嵌 run 字段，与实体序列化逐键一致）。 */
@Schema(description = "运行实体视图（与实体序列化逐键一致）")
public record EvalRunEntityVo(
        @Schema(description = "运行 ID")
        String id,
        @Schema(description = "评估集 ID")
        String setId,
        @Schema(description = "评估集版本号")
        Integer setVersion,
        @Schema(description = "作用域知识库")
        String scopeKbId,
        @Schema(description = "触发方式：manual=手动 scheduled=定时")
        String triggerKind,
        @Schema(description = "状态：running/succeeded/partial/failed/cancelled")
        String status,
        @Schema(description = "总用例数")
        Integer total,
        @Schema(description = "已完成用例数")
        Integer done,
        @Schema(description = "参与统计的 k 值（JSON 数组文本）")
        String kList,
        @Schema(description = "参数组指纹（同参数组得到同一指纹）")
        String paramsId,
        @Schema(description = "参数组摘要（JSON 数组文本）")
        String groupsJson,
        @Schema(description = "整体指标（JSON 文本）")
        String metricsJson,
        @Schema(description = "分群指标（JSON 文本）")
        String segmentsJson,
        @Schema(description = "已失效的期望块数")
        Integer staleExpected,
        @Schema(description = "超时的参数组（JSON 数组文本）")
        String timedOutGroups,
        @Schema(description = "告警说明")
        String warning,
        @Schema(description = "失败原因")
        String error,
        @Schema(description = "门禁状态：pass/below/blocked/exempted")
        String gateStatus,
        @Schema(description = "门禁明细（JSON 文本）")
        String gateJson,
        @Schema(description = "人工豁免人 uid")
        String gateExemptBy,
        @Schema(description = "豁免原因")
        String gateExemptReason,
        @Schema(description = "豁免时刻")
        LocalDateTime gateExemptAt,
        @Schema(description = "作为基线的运行 ID")
        String baselineRunId,
        @Schema(description = "评判模型引用（未启用评判为 null）")
        String judgeModel,
        @Schema(description = "总耗时（毫秒）")
        Long elapsedMs,
        @Schema(description = "开始时刻")
        LocalDateTime startedAt,
        @Schema(description = "结束时刻")
        LocalDateTime finishedAt,
        @Schema(description = "触发人 uid")
        String createdBy,
        @Schema(description = "创建时间")
        LocalDateTime createTime) {

    /** 从实体映射。 */
    public static EvalRunEntityVo from(RetrievalEvalRun r) {
        if (r == null){ return null; }
        return new EvalRunEntityVo(
                r.getId(), r.getSetId(), r.getSetVersion(), r.getScopeKbId(), r.getTriggerKind(), r.getStatus(),
                r.getTotal(), r.getDone(), r.getKList(), r.getParamsId(), r.getGroupsJson(), r.getMetricsJson(),
                r.getSegmentsJson(), r.getStaleExpected(), r.getTimedOutGroups(), r.getWarning(), r.getError(),
                r.getGateStatus(), r.getGateJson(), r.getGateExemptBy(), r.getGateExemptReason(),
                r.getGateExemptAt(), r.getBaselineRunId(), r.getJudgeModel(), r.getElapsedMs(),
                r.getStartedAt(), r.getFinishedAt(), r.getCreatedBy(), r.getCreateTime());
    }
}
