package com.wenqu.ai.vo.quota;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 租户配额总览。 */
@Schema(description = "租户配额总览")
public record QuotaOverviewVo(
        @Schema(description = "租户 ID")
        String tenantId,
        @Schema(description = "租户当前活跃并发 Run")
        int tenantConcurrencyUsed,
        @Schema(description = "租户并发上限；0=不限")
        int tenantConcurrencyLimit,
        @Schema(description = "租户当前挂起 Run")
        int tenantSuspendedUsed,
        @Schema(description = "租户挂起上限；0=不限")
        int tenantSuspendedLimit,
        @Schema(description = "各主体当前用量")
        List<QuotaSubjectUsageVo> subjects,
        @Schema(description = "近 7 天 429 拒绝次数（按本租户 API Key 调用台账统计；无 Key 时为 0）")
        long denied7d,
        @Schema(description = "平台默认值（热更可调；覆盖优先于这里）")
        List<QuotaDefaultRowVo> platformDefaults,
        @Schema(description = "近 7 天 429 拒绝按维度归因")
        List<QuotaDenialSummaryVo> deniedByDimension,
        @Schema(description = "当前挂起中的 Run（按等待时长倒序，用于识别长期挂起）")
        List<QuotaWaitingRunVo> waitingRuns
) {
}
