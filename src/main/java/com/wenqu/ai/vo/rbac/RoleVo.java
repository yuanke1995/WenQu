package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 角色行（实体全字段）。 */
@Schema(description = "角色行")
public record RoleVo(
        @Schema(description = "角色编码（小写字母开头，仅小写字母/数字/_/-）") String code,
        @Schema(description = "角色名称") String name,
        @Schema(description = "角色说明") String description,
        @Schema(description = "是否管理员级：1=是 0=否") Integer adminFlag,
        @Schema(description = "是否内置角色：1=内置 0=自定义") Integer builtin,
        @Schema(description = "状态：1=启用 0=停用") Integer status,
        @Schema(description = "创建时刻") LocalDateTime createTime,
        @Schema(description = "所属租户 ID（平台视图跨租户标注用；单租户为 null）") String tenantId,
        @Schema(description = "更新时刻") LocalDateTime updateTime) {
}
