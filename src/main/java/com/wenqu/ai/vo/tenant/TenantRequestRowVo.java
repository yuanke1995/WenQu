package com.wenqu.ai.vo.tenant;

import java.time.LocalDateTime;
import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** 租户开通申请单行（管理端清单 / 驳回返回）。 */
@Schema(description = "租户开通申请单行（管理端清单 / 驳回返回）")
public record TenantRequestRowVo(
        @Schema(description = "申请单 ID")
        String id,
        @Schema(description = "机构名称")
        String orgName,
        @Schema(description = "申请人期望的租户标识（可能为空，由批准人决定）")
        String desiredId,
        @Schema(description = "联系人")
        String contactName,
        @Schema(description = "联系邮箱（凭它与申请单号查询进度）")
        String contactEmail,
        @Schema(description = "用途说明（审批依据）")
        String purpose,
        @Schema(description = "团队规模：1-50 / 51-200 / 201-1000 / 1000+")
        String scale,
        @Schema(description = "企业域名（用于自动开通白名单匹配）")
        String domain,
        @Schema(description = "申请人是否要求单点登录")
        boolean ssoRequested,
        @Schema(description = "上传的申请材料")
        List<TenantMaterialVo> materials,
        @Schema(description = "重提时指向原被驳回的申请单 ID（首次申请为空）")
        String resubmitOf,
        @Schema(description = "状态：pending=待审 approved=已开通 rejected=已驳回")
        String status,
        @Schema(description = "状态中文文案")
        String statusLabel,
        @Schema(description = "批准后开通的租户标识（未开通为空）")
        String openedTenant,
        @Schema(description = "批准后建出的首位管理员账号（未开通为空）")
        String adminUid,
        @Schema(description = "审批人 uid（未审为空）")
        String reviewer,
        @Schema(description = "审批说明 / 驳回原因")
        String reviewNote,
        @Schema(description = "提交时间")
        LocalDateTime createTime,
        @Schema(description = "审批时刻")
        LocalDateTime reviewedAt,
        @Schema(description = "凭据送达时刻")
        LocalDateTime deliveredAt,
        @Schema(description = "已等待小时数（按提交时间现算）")
        long waitingHours) {
}
