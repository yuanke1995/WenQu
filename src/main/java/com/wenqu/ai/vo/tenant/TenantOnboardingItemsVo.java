package com.wenqu.ai.vo.tenant;

/** 新租户首登引导五项状态。 */
public record TenantOnboardingItemsVo(
        boolean password,
        boolean department,
        boolean member,
        boolean model,
        boolean kb) {
}
