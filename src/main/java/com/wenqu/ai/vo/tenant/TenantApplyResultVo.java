package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 提交租户开通申请结果（自动开通时带租户与邮件状态）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TenantApplyResultVo(
        String id,
        String status,
        boolean autoApproved,
        String tenantId,
        Boolean emailSent,
        String message) {
}
