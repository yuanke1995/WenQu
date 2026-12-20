package com.wenqu.ai.vo.tenant;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 驳回后重新申请预填视图。 */
@Schema(description = "驳回后重新申请预填视图")
public record TenantResubmitPreviewVo(
        @Schema(description = "原申请单 ID")
        String id,
        @Schema(description = "机构名称")
        String orgName,
        @Schema(description = "原期望租户标识")
        String desiredId,
        @Schema(description = "原单状态（恒为 rejected）")
        String status,
        @Schema(description = "联系人")
        String contactName,
        @Schema(description = "联系邮箱")
        String contactEmail,
        @Schema(description = "原用途说明")
        String purpose,
        @Schema(description = "原团队规模")
        String scale,
        @Schema(description = "原企业域名")
        String domain,
        @Schema(description = "原单是否要求单点登录（0/1）")
        Integer ssoRequested,
        @Schema(description = "原上传材料")
        List<TenantMaterialVo> materials,
        @Schema(description = "驳回原因（重提时参考修改）")
        String reviewNote) {
}
