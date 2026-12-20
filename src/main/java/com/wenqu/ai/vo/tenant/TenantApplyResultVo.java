package com.wenqu.ai.vo.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 提交租户开通申请结果（自动开通时带租户与邮件状态）。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "开通申请提交结果（自动开通时带租户与邮件状态）")
public record TenantApplyResultVo(
        @Schema(description = "申请单 ID（凭它与提交邮箱查询进度）")
        String id,
        @Schema(description = "申请状态：pending=待审 approved=已开通")
        String status,
        @Schema(description = "是否由域名白名单自动开通")
        boolean autoApproved,
        @Schema(description = "自动开通时生成的租户标识（未自动开通时不返回）")
        String tenantId,
        @Schema(description = "凭据邮件是否发出（未自动开通时不返回）")
        Boolean emailSent,
        @Schema(description = "给申请人的结果说明（未自动开通时不返回）")
        String message) {
}
