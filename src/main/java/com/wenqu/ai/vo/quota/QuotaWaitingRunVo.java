package com.wenqu.ai.vo.quota;

import io.swagger.v3.oas.annotations.media.Schema;

/** 当前挂起中（WAITING_HUMAN）的 Run：按等待时长倒序列出，用于识别长期挂起。 */
@Schema(description = "挂起中的 Run（含等待时长）")
public record QuotaWaitingRunVo(
        @Schema(description = "Run ID")
        String runId,
        @Schema(description = "配额主体类型")
        String subjectType,
        @Schema(description = "配额主体 ID")
        String subjectId,
        @Schema(description = "主体展示名（解析不到为 null，前端回退显示 ID）")
        String subjectName,
        @Schema(description = "会话 ID")
        String sessionId,
        @Schema(description = "等待类型（tool / ask_user / workflow 等）")
        String waitingKind,
        @Schema(description = "进入挂起的时刻（ISO 字符串）")
        String waitingSince,
        @Schema(description = "已等待分钟数")
        long waitingMinutes
) {
}
