package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.List;

/** 批量技能操作请求体：action=disable|enable|delete，names 为技能名列表。 */
@Data
@Schema(description = "技能批量操作请求")
public class SkillBatchRequest {

    @Schema(description = "批量动作：enable=启用 disable=停用 delete=删除")
    private String action;
    @Schema(description = "技能名清单")
    private List<String> names;
}
