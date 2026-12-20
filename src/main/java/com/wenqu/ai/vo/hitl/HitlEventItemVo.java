package com.wenqu.ai.vo.hitl;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 过程回放的一条事件。
 * <p>工具事件额外带「第几步/成没成/多久」等结构化字段，用量与检索事件带累计快照，
 * 卡片类事件带 {@code data}；这些按事件类型增减，故按非空下发。
 */
@Schema(description = "过程回放的一条事件")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HitlEventItemVo(
        @Schema(description = "事件 ID（自增即写入顺序）") Long id,
        @Schema(description = "事件类型") String type,
        @Schema(description = "发生时刻（毫秒时间戳）") long at,
        @Schema(description = "载荷摘要（≤240 字）") String summary,
        @Schema(description = "工具名（仅工具事件）") String name,
        @Schema(description = "工具展示名（仅工具事件）") String label,
        @Schema(description = "工具用途提示（仅工具事件）") String hint,
        @Schema(description = "工具调用状态（仅工具事件）") String status,
        @Schema(description = "工具耗时毫秒（仅工具事件且载荷带该值）") Object elapsedMs,
        @Schema(description = "步骤 ID（仅工具事件且载荷带该值）") Object stepId,
        @Schema(description = "开始时刻毫秒（仅工具事件且载荷带该值）") Object startedAtMs,
        @Schema(description = "等待审批/回答的毫秒数（仅工具事件且载荷带该值）") Object waitedMs,
        @Schema(description = "入参摘要（仅工具事件且入参完整且 ≤200 字）") String argsBrief,
        @Schema(description = "输出摘要（仅工具事件且输出非空，≤240 字）") String resultBrief,
        @Schema(description = "用量累计快照（仅 usage 事件）") Object usage,
        @Schema(description = "检索累计快照（仅 retrieved 事件）") Object retrieval,
        @Schema(description = "卡片类事件的载荷对象（仅产物/提问/审批/计划/派遣等，≤1500 字时给出）") Object data,
        @Schema(description = "子智能体名（仅 subagent 事件）") String agentName,
        @Schema(description = "子智能体过程帧数（仅 subagent 事件）") Integer frameCount,
        @Schema(description = "完整载荷原文（仅 subagent 事件，供「完整过程」回放懒取）") String payload) {
}
