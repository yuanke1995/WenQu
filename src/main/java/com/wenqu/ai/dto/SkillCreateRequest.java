package com.wenqu.ai.dto;

import lombok.Data;

/** 新建技能请求体：name/description/content/overwrite/category。 */
@Data
public class SkillCreateRequest {

    private String name;
    private String description;
    private String content;
    private Boolean overwrite;
    private String category;
}
