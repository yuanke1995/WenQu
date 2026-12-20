package com.wenqu.ai.vo.serviceaccount;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 服务账号的角色集。 */
@Schema(description = "服务账号的角色集")
public record ServiceAccountRolesVo(
        @Schema(description = "角色码列表") List<String> roles) {
}
