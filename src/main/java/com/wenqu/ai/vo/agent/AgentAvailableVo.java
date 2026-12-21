package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;

/** 对话页可选智能体（下拉项）。 */
@Schema(description = "对话页可选智能体（下拉项）")
public record AgentAvailableVo(
        @Schema(description = "智能体 ID")
        String id,
        @Schema(description = "智能体名称")
        String name,
        @Schema(description = "描述")
        String description,
        @Schema(description = "是否默认智能体：1=是 0=否")
        int isDefault,
        @Schema(description = "图标：wenqu=问渠品牌标 / emoji 字符 / 空=默认图标")
        String icon,
        @Schema(description = "是否内置「问渠」：1=是 0=否")
        int isBuiltin,
        @Schema(description = "目标模式开关：1=开 0=关（NULL 已归一为 1）")
        int goalEnabled,
        @Schema(description = "权限档位码：research/standard/autonomous（空=跟随平台默认档）")
        String permissionPreset) {
}
