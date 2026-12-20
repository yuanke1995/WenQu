package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 租户落点清单中的成员行。 */
@Schema(description = "租户落点清单中的成员行")
public record TenantInventoryMemberVo(
        @Schema(description = "成员登录账号")
        String uid,
        @Schema(description = "成员显示名")
        String username,
        @Schema(description = "所属部门 ID（未分配为空）")
        @JsonProperty("department_id") String departmentId,
        @Schema(description = "账号状态：1=启用 0=禁用")
        Integer status) {
}
