package com.wenqu.ai.vo.org;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 组映射规则（外部组 → 角色/部门）。 */
@Schema(description = "组映射规则")
public record IdentityMappingVo(
        @Schema(description = "规则 ID") String id,
        @Schema(description = "所属租户 ID") String tenantId,
        @Schema(description = "所属认证源 ID") String providerId,
        @Schema(description = "外部组名") String externalGroup,
        @Schema(description = "映射到的角色码") String roleCode,
        @Schema(description = "映射到的部门 ID（不映射部门为 null）") String departmentId,
        @Schema(description = "优先级（同组多规则取小）") Integer priority,
        @Schema(description = "创建时刻") LocalDateTime createTime) {
}
