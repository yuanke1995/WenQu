package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 部门新建/编辑请求。 */
@Data
@Schema(description = "部门新增/更新请求")
public class DepartmentRequest {
    @Schema(description = "部门名称")
    private String name;
    @Schema(description = "描述")
    private String description;
    @Schema(description = "上级部门 ID（空=顶级部门）")
    private String parentId;
}
