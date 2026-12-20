package com.wenqu.ai.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 文档版本回滚请求。 */
@Data
public class DocumentRollbackRequest {

    @NotNull(message = "缺少 version 参数")
    private Integer version;
}
