package com.wenqu.ai.dto;
import lombok.Data;
/** 深度执行计划裁决请求。 */
@Data
public class HitlPlanApprovalRequest {
    private Object approved;
    private Object revise;
    private Object supersede;
    private Object plan;
}
