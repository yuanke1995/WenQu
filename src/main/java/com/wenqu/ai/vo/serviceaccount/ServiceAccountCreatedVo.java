package com.wenqu.ai.vo.serviceaccount;

import io.swagger.v3.oas.annotations.media.Schema;

/** 新建服务账号的返回（令牌明文只此一次）。 */
@Schema(description = "新建服务账号的返回（令牌明文只此一次）")
public record ServiceAccountCreatedVo(
        @Schema(description = "服务账号 ID") String id,
        @Schema(description = "名称") String name,
        @Schema(description = "令牌明文（只此一次：立即保存，关闭后只能轮换重发）") String token,
        @Schema(description = "提示语") String tokenHint) {
}
