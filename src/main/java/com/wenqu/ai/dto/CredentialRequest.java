package com.wenqu.ai.dto;
import lombok.Data;
/** 工作流凭据新建/编辑请求。 */
@Data
public class CredentialRequest {
    private Object name;
    private Object value;
    private Object remark;
}
