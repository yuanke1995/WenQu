package com.wenqu.ai.vo.qa;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 差评样本行（可一键回流评测集）。 */
@Schema(description = "差评样本行")
public record QaBadCaseRowVo(
        @Schema(description = "消息 ID（回流与反馈定位用）") String messageId,
        @Schema(description = "所属会话 ID") String sessionId,
        @Schema(description = "问题原文") String question,
        @Schema(description = "回答正文") String answer,
        @Schema(description = "反馈说明（未填写为空串）") String feedbackText,
        @Schema(description = "当轮命中的知识块 ID") List<String> knowledgeIds,
        @Schema(description = "发生时刻（ISO 字符串）") String time) {
}
