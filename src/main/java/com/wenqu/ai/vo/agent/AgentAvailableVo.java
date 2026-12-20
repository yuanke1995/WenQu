package com.wenqu.ai.vo.agent;

/** 对话页可选智能体（下拉项）。 */
public record AgentAvailableVo(
        String id,
        String name,
        String description,
        int isDefault,
        String icon,
        int isBuiltin,
        int goalEnabled,
        String permissionPreset) {
}
