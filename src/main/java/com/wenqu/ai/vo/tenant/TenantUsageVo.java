package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 租户用量视图。 */
@Schema(description = "租户用量视图")
public record TenantUsageVo(
        @Schema(description = "成员数")
        long members,
        @Schema(description = "知识库数")
        long knowledgeBases,
        @Schema(description = "文档数")
        long documents,
        @Schema(description = "会话数")
        long sessions,
        @Schema(description = "本月消耗 tokens")
        long tokensThisMonth,
        @Schema(description = "最近活跃时间（无用量记录为空串）")
        String lastActive,
        @Schema(description = "套餐档位：trial=standard=dedicated")
        String plan,
        @Schema(description = "套餐上限")
        TenantPlanLimitsVo limits) {
}
