package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

/** 一条 deny 规则。 */
@Schema(description = "一条 deny 规则")
public record DenyRuleVo(
        @Schema(description = "授权点编码") String permissionCode,
        @Schema(description = "是否豁免：1=对管理员级也生效 0=仅对普通角色生效") Integer exempt) {
}
