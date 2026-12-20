package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 新建技能请求体：name/description/content/overwrite/category。 */
@Data
@Schema(description = "新建技能请求")
public class SkillCreateRequest {

    @Schema(description = "技能名（唯一，作为目录名）")
    private String name;
    @Schema(description = "一句话说明（模型据此判断何时用）")
    private String description;
    @Schema(description = "SKILL.md 正文")
    private String content;
    @Schema(description = "同名是否覆盖")
    private Boolean overwrite;
    @Schema(description = "分类")
    private String category;
}
