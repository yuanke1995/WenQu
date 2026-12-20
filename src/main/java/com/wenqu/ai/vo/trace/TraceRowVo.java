package com.wenqu.ai.vo.trace;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/**
 * 执行追踪列表行（对话型与工作流型共用基字段，各自追加专属字段）。
 * <p>{@code agentId/agentName/hasCitation/deepThink/hitDocCount/detailLinked/rating} 只在对话型出现，
 * {@code status/triggerType/version/workflowId} 只在工作流型出现，故这些按非空下发。
 */
@Schema(description = "执行追踪列表行")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TraceRowVo(
        @Schema(description = "记录 ID（对话型=问答日志 ID，工作流型=运行记录 ID）") String id,
        @Schema(description = "类型：chat=对话 / workflow=工作流") String kind,
        @Schema(description = "发生时刻") LocalDateTime time,
        @Schema(description = "标题（对话型=问题，工作流型=工作流名）") String title,
        @Schema(description = "副标题（对话型=回答摘要，工作流型=输入首段）") String sub,
        @Schema(description = "耗时（毫秒；未记录为 null）") Long elapsedMs,
        @Schema(description = "绑定的智能体 ID（仅对话型；未绑定为 null）") String agentId,
        @Schema(description = "绑定的智能体名（仅对话型；未绑定不返回）") String agentName,
        @Schema(description = "是否带引用（仅对话型）") Integer hasCitation,
        @Schema(description = "是否深度思考（仅对话型）") Integer deepThink,
        @Schema(description = "命中的文档数（仅对话型）") Integer hitDocCount,
        @Schema(description = "是否有可展开的详情（仅对话型）") Boolean detailLinked,
        @Schema(description = "用户评分：1=赞 0=踩（仅对话型；无反馈为 null）") Integer rating,
        @Schema(description = "运行状态（仅工作流型）") String status,
        @Schema(description = "触发方式（仅工作流型）") String triggerType,
        @Schema(description = "工作流版本号（仅工作流型）") Integer version,
        @Schema(description = "工作流 ID（仅工作流型）") String workflowId) {
}
