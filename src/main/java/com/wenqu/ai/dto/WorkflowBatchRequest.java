package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工作流批量操作请求。 */
@Data
@Schema(description = "工作流批量操作请求")
public class WorkflowBatchRequest {
    @Schema(description = "工作流 ID 清单")
    private Object ids;
    @Schema(description = "发布说明（批量发布时用）")
    private Object note;
}
