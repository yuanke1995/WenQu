package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 技能个人级启停请求体。 */
@Data
@Schema(description = "技能停用请求")
public class SkillDisabledRequest {

    @Schema(description = "是否停用：true=停用 false=启用")
    private Boolean disabled;
}
