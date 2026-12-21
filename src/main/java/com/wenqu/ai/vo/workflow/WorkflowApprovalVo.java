package com.wenqu.ai.vo.workflow;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.ToolApproval;

import java.time.LocalDateTime;

/** 工作流人工审核待审批信息（审批卡内容）。 */
@Schema(description = "工作流人工审核待审批信息（审批卡内容）")
public record WorkflowApprovalVo(
        @Schema(description = "审批记录 ID")
        String id,
        @Schema(description = "归属会话 ID（工作流审批为 run id）")
        String sessionId,
        @Schema(description = "发起该轮的用户 uid（仅本人可裁决）")
        String userId,
        @Schema(description = "归属轮次 ID（工作流审批为 null）")
        String turnId,
        @Schema(description = "子助手分支的父会话（顶层轮为 null）")
        String parentSessionId,
        @Schema(description = "子助手分支的父轮（顶层轮为 null）")
        String parentTurnId,
        @Schema(description = "待审批的工具名")
        String toolName,
        @Schema(description = "状态：PENDING/APPROVED/REJECTED/TIMEOUT（提问卡另有 CONTINUED/ANSWERED）")
        String status,
        @Schema(description = "工具入参摘要（截断 2000 字符；提问卡存 {question,options}）")
        String requestArgs,
        @Schema(description = "裁决内容（提问卡存用户所选/输入的答案）")
        String answer,
        @Schema(description = "挂起时刻")
        LocalDateTime createdAt,
        @Schema(description = "裁决或超时时刻")
        LocalDateTime resolvedAt) {

    /** 从审批实体映射为响应视图。 */
    public static WorkflowApprovalVo from(ToolApproval a) {
        if (a == null){ return null; }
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
