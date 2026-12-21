package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 租户详情视图（注册信息 + 品牌 + 用量 + 套餐上限）。 */
@Schema(description = "租户详情（注册信息 + 品牌 + 用量 + 套餐上限）")
public record TenantDetailVo(
        @Schema(description = "租户标识")
        String id,
        @Schema(description = "租户显示名")
        String name,
        @Schema(description = "状态：1=启用 0=停用 2=归档")
        int status,
        @Schema(description = "联系人")
        String contact,
        @Schema(description = "备注")
        String note,
        @Schema(description = "套餐档位：trial=试用 standard=标准 dedicated=专属")
        String plan,
        @Schema(description = "绑定的企业域名（用于子域识别登录品牌）")
        String domain,
        @Schema(description = "开通时是否勾选了「需要单点登录」")
        boolean ssoRequested,
        @Schema(description = "登录页品牌名（空=默认）")
        String brandName,
        @Schema(description = "登录页品牌图标地址（空=默认）")
        String brandLogo,
        @Schema(description = "登录页主题色（空=默认）")
        String brandColor,
        @Schema(description = "登录页提示文案（空=默认）")
        String loginHint,
        @Schema(description = "归档时刻（未归档为空串）")
        String archiveTime,
        @Schema(description = "执行归档的管理员 uid（未归档为空串）")
        String archiveBy,
        @Schema(description = "开通时间")
        String createTime,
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
        @Schema(description = "套餐上限")
        TenantPlanLimitsVo limits) {
}
