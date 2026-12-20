package com.wenqu.ai.vo.agent;

/** 权限档位名册条目。 */
public record AgentPermissionPresetVo(
        String code,
        String label,
        String summary,
        String sandboxMode,
        String sandboxLabel,
        String approvalDefault,
        boolean approvalFollowsAgent,
        boolean platformDefault) {
}
