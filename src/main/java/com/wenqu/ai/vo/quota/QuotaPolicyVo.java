package com.wenqu.ai.vo.quota;

import io.swagger.v3.oas.annotations.media.Schema;

/** 配额覆盖策略视图。 */
@Schema(description = "配额覆盖策略")
public record QuotaPolicyVo(
        @Schema(description = "策略 ID")
        String id,
        @Schema(description = "租户 ID")
        String tenantId,
        @Schema(description = "主体类型：tenant / user / api_key / share")
        String subjectType,
        @Schema(description = "主体 ID")
        String subjectId,
        @Schema(description = "维度（rate.chat / concurrency.run / suspended.run …）")
        String dimension,
        @Schema(description = "上限；0=不限")
        Integer limitValue,
        @Schema(description = "速率窗口（秒）；null=平台默认")
        Integer windowSeconds,
        @Schema(description = "最近操作人")
        String updatedBy,
        @Schema(description = "更新时间")
        String updateTime
) {
}
