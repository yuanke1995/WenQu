package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 重发凭据 / 重置首位管理员口令结果（重置口令仅在本次返回）。 */
public record TenantDeliverResultVo(
        String tenantId,
        String adminUid,
        String tenantName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String password,
        boolean emailSent,
        String email,
        boolean passwordReset,
        String note) {
}
