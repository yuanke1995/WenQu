package com.wenqu.ai.vo.auth;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 登录 / 初始化 / 接受邀请的返回。
 * <p>接受邀请时额外带 {@code tenant/tenantName}，故按非空下发。
 */
@Schema(description = "登录结果")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LoginVo(
        @Schema(description = "访问令牌（Bearer）") String token,
        @Schema(description = "登录用户画像") LoginUserVo user,
        @Schema(description = "所属租户 ID（仅接受邀请时返回）") String tenant,
        @Schema(description = "所属租户名称（仅接受邀请时返回）") String tenantName) {
}
