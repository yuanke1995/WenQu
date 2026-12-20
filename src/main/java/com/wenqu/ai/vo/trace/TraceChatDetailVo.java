package com.wenqu.ai.vo.trace;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 对话型追踪详情。
 * <p>{@code message/feedback} 只在问答日志关联到现存回答消息时出现，{@code sample} 恒出（可为 null）。
 */
@Schema(description = "对话型追踪详情")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TraceChatDetailVo(
        @Schema(description = "类型（恒为 chat）") String kind,
        @Schema(description = "问答日志实体全字段") Object log,
        @Schema(description = "回答消息全过程（未关联到消息时不返回）") TraceChatMessageVo message,
        @Schema(description = "用户反馈（无反馈时不返回）") TraceFeedbackVo feedback,
        @Schema(description = "采样池记录（未入池为 null）") Object sample) {
}
