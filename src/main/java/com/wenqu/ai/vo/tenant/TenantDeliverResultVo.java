package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 重发凭据 / 重置首位管理员口令结果（重置口令仅在本次返回）。 */
@Schema(description = "重发凭据 / 重置首位管理员口令结果")
public record TenantDeliverResultVo(
        @Schema(description = "租户标识")
        String tenantId,
        @Schema(description = "首位管理员登录账号")
        String adminUid,
        @Schema(description = "租户显示名")
        String tenantName,
        @Schema(description = "重置后的新口令（仅重置时返回；明文不落库）")
        @JsonInclude(JsonInclude.Include.NON_NULL) String password,
        @Schema(description = "凭据邮件是否发出")
        boolean emailSent,
        @Schema(description = "收件邮箱")
        String email,
        @Schema(description = "本次是否重置了口令（false=只重发提醒）")
        boolean passwordReset,
        @Schema(description = "交付说明")
        String note) {
}
