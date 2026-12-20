package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 临期授权（角色行）。 */
@Schema(description = "临期授权")
public record ExpiringGrantVo(
        @Schema(description = "成员 uid") String uid,
        @Schema(description = "角色编码") String roleCode,
        @Schema(description = "到期时刻") LocalDateTime expireAt,
        @Schema(description = "授予来源：manual=手动 / idp=身份源 / service=服务账号") String grantedBy) {
}
