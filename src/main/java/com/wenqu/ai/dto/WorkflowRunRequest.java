package com.wenqu.ai.dto;
import lombok.Data;
/** 工作流调试运行请求。 */
@Data
public class WorkflowRunRequest {
    private Object inputs;
    private Object async;
}
