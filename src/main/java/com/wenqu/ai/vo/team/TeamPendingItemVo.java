package com.wenqu.ai.vo.team;

import io.swagger.v3.oas.annotations.media.Schema;

/** 团队成员当前挂起的待确认项（工具审批卡）。 */
@Schema(description = "团队成员待确认项")
public record TeamPendingItemVo(
        @Schema(description = "审批 ID（去成员会话处理时使用）") String approvalId,
        @Schema(description = "成员会话 ID") String memberSessionId,
        @Schema(description = "成员显示名") String memberName,
        @Schema(description = "工具名（模型侧名）") String tool,
        @Schema(description = "工具展示名（与实时审批卡同源）") String label,
        @Schema(description = "工具用途提示") String hint,
        @Schema(description = "调用参数摘要") String args,
        @Schema(description = "模型请求审批的原因说明") String reason,
        @Schema(description = "挂起时刻（毫秒时间戳）") long createdAt,
        @Schema(description = "剩余等待时间（毫秒）") long remainingMs,
        @Schema(description = "唤醒句柄是否还在本进程") boolean live) {
}
