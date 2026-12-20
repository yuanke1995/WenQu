package com.wenqu.ai.vo.hitl;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 待批准的工具执行卡（刷新/换设备后重建用）。
 * <p>{@code parentSessionId} 只在分支卡上出现，{@code reason} 只在审批请求带「为什么问」时出现，
 * 故按非空下发。
 */
@Schema(description = "待批准的工具执行卡")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HitlToolApprovalVo(
        @Schema(description = "审批 ID（裁决时回传）") String approvalId,
        @Schema(description = "归属轮次 ID（分支卡挂回父轮）") String turnId,
        @Schema(description = "发起该卡的子会话 ID（分支轮才有）") String parentSessionId,
        @Schema(description = "工具名（模型侧名，如 execute）") String tool,
        @Schema(description = "工具展示名（与实时审批卡同源）") String label,
        @Schema(description = "工具用途提示（与实时审批卡同源）") String hint,
        @Schema(description = "调用参数（原始 JSON 文本，已截断）") String args,
        @Schema(description = "模型请求这次审批的原因说明（未提供时不返回）") String reason,
        @Schema(description = "审批等待窗口（毫秒）") long timeoutMs,
        @Schema(description = "剩余等待时间（毫秒）") long remainingMs,
        @Schema(description = "创建时刻（毫秒时间戳）") long createdAt,
        @Schema(description = "唤醒句柄是否还在本进程（false=批准送不回模型）") boolean live) {
}
