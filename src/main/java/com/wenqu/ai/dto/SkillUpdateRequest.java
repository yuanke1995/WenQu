package com.wenqu.ai.dto;

import lombok.Data;

/** 编辑技能请求体：description/content/category（技能名不可改）。 */
@Data
public class SkillUpdateRequest {

    private String description;
    private String content;
    private String category;
}
