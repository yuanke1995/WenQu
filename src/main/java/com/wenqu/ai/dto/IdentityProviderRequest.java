package com.wenqu.ai.dto;
import lombok.Data;
/** 认证源新建/编辑请求。 */
@Data
public class IdentityProviderRequest {
    private Object type;
    private Object name;
    private Object enabled;
    private Object defaultRole;
    private Object defaultDepartment;
    private Object autoCreateUser;
    private Object sortOrder;
    private Object config;
    private Object tenantId;
}
