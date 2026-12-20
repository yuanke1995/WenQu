package com.wenqu.ai.dto;
import lombok.Data;
/** 角色权限绑定保存请求。 */
@Data
public class RolePermissionsRequest {
    private Object menuIds;
    private Object permissions;
    private Object denies;
}
