package com.wenqu.ai.dto;
import lombok.Data;
/** 角色新建/编辑请求。 */
@Data
public class RoleSaveRequest {
    private Object code;
    private Object name;
    private Object description;
    private Object adminFlag;
    private Object status;
}
