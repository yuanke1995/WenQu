package com.wenqu.ai.vo.rbac;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 授权点目录条目。 */
@Schema(description = "授权点目录条目")
public record PermissionCatalogVo(
        @Schema(description = "授权点编码（如 user:read）") String code,
        @Schema(description = "展示名（管理员可改名）") String name,
        @Schema(description = "所属模块") String module,
        @Schema(description = "是否只读授权点：1=名下端点全为 GET / 个人资产点") Integer readonly,
        @Schema(description = "登记时刻") LocalDateTime createTime) {
}
