package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 批量技能操作请求体：action=disable|enable|delete，names 为技能名列表。 */
@Data
public class SkillBatchRequest {

    private String action;
    private List<String> names;
}
