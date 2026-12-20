package com.wenqu.ai.vo.hitl;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 提问卡的一道题。
 * <p>{@code topic} 为空时不下发，{@code multi} 仅在可多选时为 true 下发——与实时卡同形。
 */
@Schema(description = "提问卡中的一道题")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HitlAskQuestionVo(
        @Schema(description = "题目分组标题（无分组时不返回）") String topic,
        @Schema(description = "题干") String question,
        @Schema(description = "选项列表") List<String> options,
        @Schema(description = "是否可多选（单选时不返回该键）") Boolean multi) {
}
