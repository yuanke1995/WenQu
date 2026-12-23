package com.wenqu.ai.vo.protocol;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 开放运行审批提交结果。 */
@Schema(description = "开放运行审批提交结果。")
public record OpenRunApprovalVo(
        @Schema(description = "运行 ID")
        String runId,
        @Schema(description = "审批 ID")
        String approvalId,
        @Schema(description = "审批卡类型")
        String kind,
        @Schema(description = "裁决结果")
        String decision,
        @Schema(description = "是否受理")
        boolean accepted,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "自动放行的兄弟审批")
        List<String> autoResolved
) {
}
