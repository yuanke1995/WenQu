package com.wenqu.ai.dto;

import lombok.Data;

/** 更新工作区设置（各字段传才改）。 */
@Data
public class ProjectUpdateRequest {
    private String name;
    private Boolean memoryIsolated;
    private String icon;
    private String color;
}
