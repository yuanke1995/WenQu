package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 套餐档位上限。 */
@Schema(description = "套餐档位上限")
public record TenantPlanLimitsVo(
        @Schema(description = "档位显示名：试用/标准/专属")
        String label,
        @Schema(description = "成员数上限")
        int members) {
}
