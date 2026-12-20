package com.wenqu.ai.vo.provider;

import java.util.List;
import java.util.Map;

/** 供应商被引用清单（停用/删除前定位「该去改哪几处」）。 */
public record ProviderReferencesVo(
        int total,
        int editableCount,
        List<ProviderReferenceVo> items,
        Map<String, Integer> byKind,
        boolean hasBlocking,
        int sessionOverrideCount) {
}
