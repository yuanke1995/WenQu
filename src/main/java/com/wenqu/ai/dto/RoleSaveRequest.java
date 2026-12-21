package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 角色新建/编辑请求。 */
@Data
@Schema(description = "角色新增/更新请求")
public class RoleSaveRequest {
    @Schema(description = "角色码（唯一）")
    private Object code;
    @Schema(description = "角色名称")
    private Object name;
    @Schema(description = "描述")
    private Object description;
    @Schema(description = "是否管理员级角色：1=是 0=否")
    private Object adminFlag;
    @Schema(description = "状态：1=启用 0=停用")
    private Object status;
}
