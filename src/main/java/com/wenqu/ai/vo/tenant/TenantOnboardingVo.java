package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 新租户首登引导状态（单租户部署只回 required=false、done=true）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TenantOnboardingVo(
        boolean required,
        boolean done,
        TenantOnboardingItemsVo items,
        Integer completed,
        Integer total) {
}
