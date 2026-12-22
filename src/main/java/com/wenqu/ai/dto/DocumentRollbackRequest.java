package com.wenqu.ai.dto;

import jakarta.validation.constraints.NotNull;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 文档版本回滚请求。 */
@Data
@Schema(description = "文档版本回滚请求")
public class DocumentRollbackRequest {

    @NotNull(message = "缺少 version 参数")
    @Schema(description = "要回滚到的历史版本号")
    private Integer version;
}
