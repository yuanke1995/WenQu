package com.wenqu.ai.vo.trace;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/**
 * 采样池行。
 * <p>{@code question/answerSummary/elapsedMs} 只在关联问答日志仍存在时出现，故按非空下发。
 */
@Schema(description = "采样池行")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TracePoolRowVo(
        @Schema(description = "样本 ID") String id,
        @Schema(description = "关联的问答日志 ID") String qaLogId,
        @Schema(description = "采样来源：bad=差评 / nohit=无引用 / random=随机") String source,
        @Schema(description = "状态：pending=待标注 / labeled=已标注 / dismissed=已忽略") String status,
        @Schema(description = "标注备注（未填写为 null）") String note,
        @Schema(description = "入池时刻") LocalDateTime createdAt,
        @Schema(description = "标注时刻（未标注为 null）") LocalDateTime labeledAt,
        @Schema(description = "标注人 uid（未标注为 null）") String labeledBy,
        @Schema(description = "问题原文（关联问答已删时不返回）") String question,
        @Schema(description = "回答摘要（关联问答已删时不返回）") String answerSummary,
        @Schema(description = "耗时毫秒（关联问答已删时不返回）") Integer elapsedMs) {
}
