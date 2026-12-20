package com.wenqu.ai.vo.provider;

import java.util.List;

/** 选择器里的供应商分组（供应商级额度标记供只读分组头）。 */
public record ProviderGroupVo(
        String providerId,
        String name,
        String icon,
        boolean quotaBlocked,
        String quotaMessage,
        List<ProviderModelOptionVo> models) {
}
