package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 租户落点清单中的成员行。 */
public record TenantInventoryMemberVo(
        String uid,
        String username,
        @JsonProperty("department_id") String departmentId,
        Integer status) {
}
