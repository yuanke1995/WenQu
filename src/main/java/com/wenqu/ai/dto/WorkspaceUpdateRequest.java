package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 更新工作区设置（各字段传才改）。 */
@Data
@Schema(description = "编辑工作区请求")
public class WorkspaceUpdateRequest {
    @Schema(description = "名称")
    private String name;
    @Schema(description = "是否隔离记忆")
    private Boolean memoryIsolated;
    @Schema(description = "图标")
    private String icon;
    @Schema(description = "颜色")
    private String color;
}
