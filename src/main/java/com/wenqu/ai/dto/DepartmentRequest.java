package com.wenqu.ai.dto;
import lombok.Data;
/** 部门新建/编辑请求。 */
@Data
public class DepartmentRequest {
    private String name;
    private String description;
    private String parentId;
}
