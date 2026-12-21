package com.wenqu.ai.vo.agent;

import io.swagger.v3.oas.annotations.media.Schema;

/** 权限档位名册条目。 */
@Schema(description = "权限档位名册条目")
public record AgentPermissionPresetVo(
        @Schema(description = "档位码：research/standard/autonomous")
        String code,
        @Schema(description = "档位显示名")
        String label,
        @Schema(description = "一句话说明这一档能做什么")
        String summary,
        @Schema(description = "配套的沙盒执行档码")
        String sandboxMode,
        @Schema(description = "沙盒执行档显示名")
        String sandboxLabel,
        @Schema(description = "该档建议的审批模式（空=不附建议，跟随智能体自身设置）")
        String approvalDefault,
        @Schema(description = "是否跟随智能体自身审批模式（approvalDefault 为空即 true）")
        boolean approvalFollowsAgent,
        @Schema(description = "是否为平台默认档（仅 standard 为 true）")
        boolean platformDefault) {
}
