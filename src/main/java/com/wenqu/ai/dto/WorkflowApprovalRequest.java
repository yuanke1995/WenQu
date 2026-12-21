package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工作流人工审核裁决请求。 */
@Schema(description = "工作流审批裁决请求")
@Data
public class WorkflowApprovalRequest  {
    @Schema(description = "是否批准（true=走 approve 分支 false=走 reject 分支）")
    private Object approved;
}
