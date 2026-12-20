package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 权限域概览（权限页首屏 + 角色统计）。 */
@Schema(description = "权限域概览")
public record RoleOverviewVo(
        @Schema(description = "汇总数字") RoleOverviewSummaryVo summary,
        @Schema(description = "逐角色统计") List<RoleStatsVo> roles) {
}
