package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 选择器里的供应商分组（供应商级额度标记供只读分组头）。 */
@Schema(description = "选择器里的供应商分组")
public record ProviderGroupVo(
        @Schema(description = "供应商 ID")
        String providerId,
        @Schema(description = "供应商名称")
        String name,
        @Schema(description = "图标（空=前端字母头像）")
        String icon,
        @Schema(description = "该供应商是否额度不足（整供应商级：同一 Key 下全部模型都调不通）")
        boolean quotaBlocked,
        @Schema(description = "额度不足原因（网关原文摘要）")
        String quotaMessage,
        @Schema(description = "该供应商下可用模型")
        List<ProviderModelOptionVo> models) {
}
