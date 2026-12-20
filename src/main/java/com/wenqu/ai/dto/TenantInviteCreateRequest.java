package com.wenqu.ai.dto;

import lombok.Data;

/** 生成租户邀请请求。 */
@Data
public class TenantInviteCreateRequest {
    private String roleIds;
    private String deptId;
    private String email;
    private Integer maxUses;
    private Integer expireDays;
}
