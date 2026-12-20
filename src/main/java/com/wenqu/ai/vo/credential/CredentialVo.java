package com.wenqu.ai.vo.credential;

import io.swagger.v3.oas.annotations.media.Schema;

/** 工作流凭据（值脱敏）。 */
@Schema(description = "工作流凭据（值已脱敏）")
public record CredentialVo(
        @Schema(description = "凭据 ID") String id,
        @Schema(description = "凭据名称（同用户内唯一）") String name,
        @Schema(description = "说明") String remark,
        @Schema(description = "脱敏值（**** + 末 4 位）") String valueMasked,
        @Schema(description = "创建时刻（ISO 字符串）") String createTime,
        @Schema(description = "更新时刻（ISO 字符串）") String updateTime) {
}
