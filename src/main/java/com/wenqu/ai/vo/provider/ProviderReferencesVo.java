package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/** 供应商被引用清单（停用/删除前定位「该去改哪几处」）。 */
@Schema(description = "供应商被引用清单")
public record ProviderReferencesVo(
        @Schema(description = "引用总数")
        int total,
        @Schema(description = "可就地修改的引用数")
        int editableCount,
        @Schema(description = "逐处引用")
        List<ProviderReferenceVo> items,
        @Schema(description = "按引用类型计数（类型码 → 条数）")
        Map<String, Integer> byKind,
        @Schema(description = "是否存在不可就地修改的引用（需额外处理）")
        boolean hasBlocking,
        @Schema(description = "仍选着本供应商模型的会话数（0=按钮不出现）")
        int sessionOverrideCount) {
}
