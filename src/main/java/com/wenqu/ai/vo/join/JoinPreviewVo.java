package com.wenqu.ai.vo.join;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 邀请加入页预览。 */
@Schema(description = "邀请加入页预览（品牌 + 邀请约束）")
public record JoinPreviewVo(
        @Schema(description = "租户 ID") String tenantId,
        @Schema(description = "租户名称") String tenantName,
        @Schema(description = "品牌显示名") String brandName,
        @Schema(description = "品牌 Logo 地址") String brandLogo,
        @Schema(description = "品牌主色") String brandColor,
        @Schema(description = "邀请人显示名（取不到为空串）") String inviterName,
        @Schema(description = "加入后授予的角色码") List<String> roles,
        @Schema(description = "邀请到期时刻（ISO 字符串；长期有效为空串）") String expiresAt,
        @Schema(description = "是否限定邮箱（true=需填写邀请里绑定的邮箱）") boolean emailBound,
        @Schema(description = "可用次数上限（0=不限）") int maxUses,
        @Schema(description = "已使用次数") int usedCount) {
}
