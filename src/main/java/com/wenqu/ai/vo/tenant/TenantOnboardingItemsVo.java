package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 新租户首登引导五项状态。 */
@Schema(description = "首登引导五项完成状态")
public record TenantOnboardingItemsVo(
        @Schema(description = "是否已修改初始口令（按审计事件判定）")
        boolean password,
        @Schema(description = "是否已建部门")
        boolean department,
        @Schema(description = "是否已邀请成员（成员数 >1）")
        boolean member,
        @Schema(description = "是否已有可用聊天模型")
        boolean model,
        @Schema(description = "是否已建知识库")
        boolean kb) {
}
