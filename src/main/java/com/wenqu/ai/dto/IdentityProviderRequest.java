package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 认证源新建/编辑请求。 */
@Data
@Schema(description = "认证源新增/更新请求")
public class IdentityProviderRequest {
    @Schema(description = "认证源类型：oidc/saml/ldap/scim")
    private Object type;
    @Schema(description = "显示名")
    private Object name;
    @Schema(description = "是否启用")
    private Object enabled;
    @Schema(description = "新用户默认角色码")
    private Object defaultRole;
    @Schema(description = "新用户默认部门 ID")
    private Object defaultDepartment;
    @Schema(description = "首次登录是否自动建号")
    private Object autoCreateUser;
    @Schema(description = "排序值（小在前）")
    private Object sortOrder;
    @Schema(description = "类型相关配置 JSON（如 issuer/clientId/证书；密钥加密入库）")
    private Object config;
    @Schema(description = "归属租户（仅平台级管理员可指定）")
    private Object tenantId;
}
