package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/**
 * 单张审批/提问/计划卡记录（深链恢复时按 ID 取一次）。
 * <p>字段与 {@code c_ai_tool_approval} 行一一对应，含审计列（裁决答案、裁决时刻）；
 * 前端据此判断「还在等你」「已处理」「不属于本会话」。
 */
@Schema(description = "单张审批/提问/计划卡记录")
public record HitlApprovalRecordVo(
        @Schema(description = "卡片 ID") String id,
        @Schema(description = "发起该卡的会话 ID（分支卡为子会话）") String sessionId,
        @Schema(description = "归属用户 uid") String userId,
        @Schema(description = "发起该卡的轮次 ID") String turnId,
        @Schema(description = "分支卡所属的父会话 ID（非分支卡为 null）") String parentSessionId,
        @Schema(description = "分支卡挂回的父轮 ID（非分支卡为 null）") String parentTurnId,
        @Schema(description = "卡种：工具名 / askUser=提问卡 / planApproval=计划卡") String toolName,
        @Schema(description = "状态：PENDING=待处理 / CONTINUED=提问卡前台已继续 / APPROVED / REJECTED"
                + " / REVISED / TIMEOUT / ANSWERED")
        String status,
        @Schema(description = "调用参数或卡片载荷（原始 JSON 文本，已截断）") String requestArgs,
        @Schema(description = "用户裁决时的答案/改稿/意见（未裁决为 null）") String answer,
        @Schema(description = "创建时刻") LocalDateTime createdAt,
        @Schema(description = "裁决时刻（未裁决为 null）") LocalDateTime resolvedAt) {
}
