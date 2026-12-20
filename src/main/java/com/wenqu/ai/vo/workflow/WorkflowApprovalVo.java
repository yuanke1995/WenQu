package com.wenqu.ai.vo.workflow;

import com.wenqu.ai.model.ToolApproval;

import java.time.LocalDateTime;

/** 工作流人工审核待审批信息（审批卡内容）。 */
public record WorkflowApprovalVo(
        String id,
        String sessionId,
        String userId,
        String turnId,
        String parentSessionId,
        String parentTurnId,
        String toolName,
        String status,
        String requestArgs,
        String answer,
        LocalDateTime createdAt,
        LocalDateTime resolvedAt) {

    /** 从审批实体映射为响应视图。 */
    public static WorkflowApprovalVo from(ToolApproval a) {
        if (a == null) return null;
        return new WorkflowApprovalVo(
                a.getId(),
                a.getSessionId(),
                a.getUserId(),
                a.getTurnId(),
                a.getParentSessionId(),
                a.getParentTurnId(),
                a.getToolName(),
                a.getStatus(),
                a.getRequestArgs(),
                a.getAnswer(),
                a.getCreatedAt(),
                a.getResolvedAt());
    }
}
