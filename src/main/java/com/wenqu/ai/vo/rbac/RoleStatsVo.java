package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 单个角色的统计行。 */
@Schema(description = "单个角色的统计行")
public record RoleStatsVo(
        @Schema(description = "角色编码") String code,
        @Schema(description = "成员数（只算未过期授权）") long memberCount,
        @Schema(description = "绑定菜单数（只算可见菜单）") long menuCount,
        @Schema(description = "允许授权点数") long permissionCount,
        @Schema(description = "deny 规则数") long denyCount,
        @Schema(description = "角色最近更新时刻") LocalDateTime lastUpdated) {
}
