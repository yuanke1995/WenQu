package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 角色的数据范围。 */
@Schema(description = "角色的数据范围")
public record RoleDataScopeVo(
        @Schema(description = "角色编码") String roleCode,
        @Schema(description = "范围类型：all=全部 / own=仅本人 / department=本部门 / department_and_children=本部门及下级")
        String scopeType,
        @Schema(description = "范围部门 ID（仅 department 类范围有值）") String departmentId,
        @Schema(description = "创建时刻（从未保存过为 null）") LocalDateTime createTime,
        @Schema(description = "更新时刻（从未保存过为 null）") LocalDateTime updateTime) {
}
