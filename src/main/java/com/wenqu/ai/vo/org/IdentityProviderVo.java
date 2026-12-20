package com.wenqu.ai.vo.org;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/**
 * 认证源视图（配置里的敏感字段已掩码）。
 * <p>认证源属性空值同样带键；{@code tenantId/tenantName} 只在多租户部署时出现，故按非空下发。
 */
@Schema(description = "认证源（敏感配置已掩码）")
public record IdentityProviderVo(
        @Schema(description = "认证源 ID") String id,
        @Schema(description = "类型：oidc / saml / ldap / scim") String type,
        @Schema(description = "显示名") String name,
        @Schema(description = "是否启用：1=启用 0=停用") Integer enabled,
        @Schema(description = "首次登录自动授予的默认角色码") String defaultRole,
        @Schema(description = "首次登录自动归属的默认部门 ID") String defaultDepartment,
        @Schema(description = "是否自动创建本地账号：1=是 0=否") Integer autoCreateUser,
        @Schema(description = "排序值") Integer sortOrder,
        @Schema(description = "连接配置（敏感字段以 **** 掩码）") Map<String, Object> config,
        @Schema(description = "已绑定该认证源的成员数") long boundUsers,
        @Schema(description = "所属租户 ID（仅多租户部署时返回）")
        @JsonInclude(JsonInclude.Include.NON_NULL) String tenantId,
        @Schema(description = "所属租户名称（仅多租户部署时返回）")
        @JsonInclude(JsonInclude.Include.NON_NULL) String tenantName) {
}
