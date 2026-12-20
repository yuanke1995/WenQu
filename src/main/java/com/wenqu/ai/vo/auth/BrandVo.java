package com.wenqu.ai.vo.auth;

import io.swagger.v3.oas.annotations.media.Schema;

/** 租户品牌（登录页与页头展示）。 */
@Schema(description = "租户品牌信息")
public record BrandVo(
        @Schema(description = "租户 ID（不存在或停用时回落默认租户）") String tenantId,
        @Schema(description = "租户名称") String name,
        @Schema(description = "品牌显示名（空=用租户名）") String brandName,
        @Schema(description = "品牌 Logo 地址") String brandLogo,
        @Schema(description = "品牌主色") String brandColor,
        @Schema(description = "登录页提示语") String loginHint,
        @Schema(description = "请求的租户是否可用（false=已回落到默认租户）") boolean available) {
}
