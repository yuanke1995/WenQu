package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 对外工作流触发请求。 */
@Schema(description = "对外 API 触发工作流请求")
@Data
public class WorkflowRunApiRequest  {
    @Schema(description = "开始节点入参（{{start.key}} 取值来源）")
    private Object inputs;
}
