package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 角色数据范围保存请求。 */
@Data
@Schema(description = "角色数据范围请求")
public class RoleDataScopeRequest {
    @Schema(description = "数据范围类型：all=全部 dept=本部门 self=仅本人")
    private Object scopeType;
    @Schema(description = "部门 ID（scopeType=dept 时必填）")
    private Object departmentId;
}
