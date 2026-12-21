package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工作流调试运行请求。 */
@Data
@Schema(description = "工作流调试运行请求")
public class WorkflowRunRequest {
    @Schema(description = "开始节点入参（{{start.key}} 取值来源）")
    private Object inputs;
    @Schema(description = "是否异步执行（true=创建即返回 queued，前端订阅进度流）")
    private Object async;
}
