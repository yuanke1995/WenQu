package com.wenqu.ai.dto;
import lombok.Data;
/** 工作流新建/导入/编辑请求。 */
@Data
public class WorkflowSaveRequest {
    private Object name;
    private Object description;
    private Object dsl;
    private Object projectId;
}
