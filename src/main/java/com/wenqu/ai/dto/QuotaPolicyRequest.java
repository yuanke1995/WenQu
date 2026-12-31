package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 新增/覆盖一条配额策略的请求体。 */
@Schema(description = "配额覆盖策略请求")
public record QuotaPolicyRequest(
        @Schema(description = "租户 ID（平台管理员必填；租户管理员可空，强制为本租户）")
        String tenantId,
        @Schema(description = "主体类型：tenant / user / api_key / share")
        String subjectType,
        @Schema(description = "主体 ID（tenant 级可空，等于租户 ID）")
        String subjectId,
        @Schema(description = "维度（rate.chat / concurrency.run / suspended.run …）")
        String dimension,
        @Schema(description = "上限；0=不限")
        Integer limitValue,
        @Schema(description = "速率窗口（秒，仅 rate.* 维度可用；空=平台默认）")
        Integer windowSeconds
) {
}
