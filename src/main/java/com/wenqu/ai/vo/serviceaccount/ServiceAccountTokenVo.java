package com.wenqu.ai.vo.serviceaccount;

import io.swagger.v3.oas.annotations.media.Schema;

/** 轮换服务账号令牌的结果。 */
@Schema(description = "轮换服务账号令牌的结果")
public record ServiceAccountTokenVo(
        @Schema(description = "新的令牌明文（只此一次）") String token) {
}
