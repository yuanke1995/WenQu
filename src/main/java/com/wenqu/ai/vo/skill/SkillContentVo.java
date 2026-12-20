package com.wenqu.ai.vo.skill;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 技能正文（对话里「查看技能原文」用）。
 * <p>{@code raw} 只对本人技能返回（内置技能没有落盘原文），故按非空下发。
 */
@Schema(description = "技能正文")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SkillContentVo(
        @Schema(description = "技能名") String name,
        @Schema(description = "技能描述") String description,
        @Schema(description = "来源：builtin / user / workspace") String source,
        @Schema(description = "是否已被本人停用") boolean disabled,
        @Schema(description = "SKILL.md 正文（去掉 frontmatter）") String content,
        @Schema(description = "SKILL.md 原文（含 frontmatter；仅本人技能）") String raw) {
}
