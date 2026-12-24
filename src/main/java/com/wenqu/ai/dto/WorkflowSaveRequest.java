package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工作流新建/导入/编辑请求。 */
@Data
@Schema(description = "工作流新建/更新请求")
public class WorkflowSaveRequest {
    @Schema(description = "工作流名称")
    private Object name;
    @Schema(description = "描述")
    private Object description;
    @Schema(description = "工作流定义 JSON（必须通过结构校验）")
    private Object dsl;
    @Schema(description = "归属工作区 ID（空=不挂工作区）")
    private Object workspaceId;
}
