package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;

/** 能力名册条目（工具 family/name/label/cardLabel）。 */
@Schema(description = "能力名册条目（工具 family/name/label/cardLabel）")
public record AgentToolCatalogVo(
        @Schema(description = "工具族码")
        String family,
        @Schema(description = "工具族中文名")
        String familyLabel,
        @Schema(description = "工具名（模型侧调用的标识）")
        String name,
        @Schema(description = "工具中文名")
        String label,
        @Schema(description = "工具卡上显示的短名")
        String cardLabel) {
}
