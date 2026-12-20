package com.wenqu.ai.dto;
import lombok.Data;
/** 工作流批量操作请求。 */
@Data
public class WorkflowBatchRequest {
    private Object ids;
    private Object note;
}
