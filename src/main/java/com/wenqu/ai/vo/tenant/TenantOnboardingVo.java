package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 新租户首登引导状态（单租户部署只回 required=false、done=true）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "新租户首登引导状态")
public record TenantOnboardingVo(
        @Schema(description = "是否需要引导（单租户部署为 false）")
        boolean required,
        @Schema(description = "五项是否全部完成")
        boolean done,
        @Schema(description = "逐项完成状态（不需要引导时不返回）")
        TenantOnboardingItemsVo items,
        @Schema(description = "已完成项数（不需要引导时不返回）")
        Integer completed,
        @Schema(description = "总项数，恒为 5（不需要引导时不返回）")
        Integer total) {
}
