package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.List;

/** 批量启停请求：status 缺省按 0（生效）处理。 */
@Data
@Schema(description = "文档批量启停请求")
public class DocumentBatchStatusRequest {

    @Schema(description = "文档 ID 清单")
    private List<String> ids;
    @Schema(description = "目标状态：0=生效 1=弃用")
    private Integer status;
}
