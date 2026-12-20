package com.wenqu.ai.vo.user;

import io.swagger.v3.oas.annotations.media.Schema;

/** 批量操作失败的一条。 */
@Schema(description = "批量操作失败明细")
public record UserBatchFailureVo(
        @Schema(description = "失败的 uid") String uid,
        @Schema(description = "失败原因（IdP 角色不可改 / 最后一名管理员 / 角色不存在等）") String reason) {
}
