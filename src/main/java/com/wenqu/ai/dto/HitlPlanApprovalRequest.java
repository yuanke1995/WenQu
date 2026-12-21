package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 深度执行计划裁决请求。 */
@Data
@Schema(description = "计划审批裁决请求")
public class HitlPlanApprovalRequest {
    @Schema(description = "是否批准")
    private Object approved;
    @Schema(description = "修改意见（approved=false 时可带）")
    private Object revise;
    @Schema(description = "是否作废本轮计划")
    private Object supersede;
    @Schema(description = "修订后的计划内容")
    private Object plan;
}
