package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工作流凭据新建/编辑请求。 */
@Data
@Schema(description = "凭据新增/更新请求")
public class CredentialRequest {
    @Schema(description = "凭据名称（工作流节点按名引用）")
    private Object name;
    @Schema(description = "凭据明文（保存时加密入库）")
    private Object value;
    @Schema(description = "备注")
    private Object remark;
}
