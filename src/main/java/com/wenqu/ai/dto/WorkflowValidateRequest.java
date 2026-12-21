package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工作流 DSL 校验请求。 */
@Schema(description = "工作流 DSL 校验请求")
@Data
public class WorkflowValidateRequest  {
    @Schema(description = "要校验的工作流定义 JSON")
    private Object dsl;
}
