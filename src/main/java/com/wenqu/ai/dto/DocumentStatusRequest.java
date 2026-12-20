package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 单文档启停请求：0=生效，1=弃用。 */
@Data
@Schema(description = "文档启停请求")
public class DocumentStatusRequest {

    @NotNull(message = "缺少 status 参数")
    @Schema(description = "目标状态：0=生效 1=弃用")
    private Integer status;
}
