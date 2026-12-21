package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工具执行审批请求。 */
@Schema(description = "审批卡裁决请求")
@Data
public class HitlApprovalRequest  {
    @Schema(description = "是否批准")
    private Object approved;
    @Schema(description = "裁决范围（单次/本轮等）")
    private Object scope;
    @Schema(description = "裁决说明")
    private Object reason;
}
