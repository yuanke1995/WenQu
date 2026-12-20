package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 编辑技能请求体：description/content/category（技能名不可改）。 */
@Data
@Schema(description = "编辑技能请求")
public class SkillUpdateRequest {

    @Schema(description = "一句话说明")
    private String description;
    @Schema(description = "SKILL.md 正文")
    private String content;
    @Schema(description = "分类")
    private String category;
}
