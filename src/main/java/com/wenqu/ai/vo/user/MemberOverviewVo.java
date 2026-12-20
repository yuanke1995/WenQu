package com.wenqu.ai.vo.user;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/** 成员域概览（成员管理页首屏统计条）。 */
@Schema(description = "成员域概览")
public record MemberOverviewVo(
        @Schema(description = "在册成员总数") long total,
        @Schema(description = "启用中的成员数") long active,
        @Schema(description = "已禁用的成员数") long disabled,
        @Schema(description = "未分配部门的成员数") long unassignedDept,
        @Schema(description = "今日已登录的成员数") long loggedInToday,
        @Schema(description = "30 天未登录的成员数") long inactive30d,
        @Schema(description = "当前锁定中的成员数") long locked,
        @Schema(description = "在途邀请数（有效且未过期未用尽）") long pendingInvites,
        @Schema(description = "7 天内到期的角色授权数") long expiringGrants,
        @Schema(description = "认证方式分布（键：local 或认证源 ID）") Map<String, Long> byAuthSource,
        @Schema(description = "部门人数分布（键：部门 ID 或 __unassigned__）") Map<String, Long> departmentCounts) {
}
