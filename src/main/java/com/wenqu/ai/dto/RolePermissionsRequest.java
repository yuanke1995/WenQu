package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 角色权限绑定保存请求。 */
@Data
@Schema(description = "角色授权请求")
public class RolePermissionsRequest {
    @Schema(description = "可见菜单 ID 清单")
    private Object menuIds;
    @Schema(description = "授予的授权点清单")
    private Object permissions;
    @Schema(description = "显式拒绝的授权点清单")
    private Object denies;
}
