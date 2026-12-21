package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;

/** 开通邀请 / 租户邀请的创建结果（明文 token 只出现一次）。 */
@Schema(description = "邀请链接生成结果（明文 token 只出现一次）")
public record TenantInviteLinkVo(
        @Schema(description = "邀请记录 ID")
        String id,
        @Schema(description = "邀请链接路径（/join/{token} 或 /open/{token}），token 即凭据")
        String path,
        @Schema(description = "token 前 8 位（列表页展示用，不能用于接受邀请）")
        String tokenPrefix,
        @Schema(description = "过期时刻")
        String expiresAt,
        @Schema(description = "可用次数上限（0=不限）")
        int maxUses) {
}
