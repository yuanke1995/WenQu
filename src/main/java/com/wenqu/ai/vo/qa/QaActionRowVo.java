package com.wenqu.ai.vo.qa;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 待办队列的一行（差评 / 知识缺口 / 待标注三源合一）。
 * <p>各源专属字段只在对应类型出现，故按非空下发。
 */
@Schema(description = "待办队列的一行")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record QaActionRowVo(
        @Schema(description = "待办类型：bad=差评 / gap=知识缺口 / pool=待标注") String type,
        @Schema(description = "问题原文") String question,
        @Schema(description = "发生时刻") LocalDateTime at,
        @Schema(description = "一句话说明") String meta,
        @Schema(description = "被问次数（仅知识缺口）") Long count,
        @Schema(description = "关联消息 ID（仅差评）") String messageId,
        @Schema(description = "期望命中的知识块（仅差评）") List<String> knowledgeIds,
        @Schema(description = "回答正文（仅差评）") String answer,
        @Schema(description = "样本 ID（仅待标注）") String sampleId,
        @Schema(description = "关联问答日志 ID（仅待标注）") String qaLogId,
        @Schema(description = "回答摘要（仅待标注）") String answerSummary,
        @Schema(description = "采样来源（仅待标注）") String source) {
}
