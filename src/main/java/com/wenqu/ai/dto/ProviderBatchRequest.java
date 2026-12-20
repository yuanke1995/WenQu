package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.List;

/** 供应商批量操作请求（ids；批量启停另带 enabled）。 */
@Data
@Schema(description = "供应商批量操作请求")
public class ProviderBatchRequest {
    @Schema(description = "供应商 ID 清单（批量核验时逐条判权）")
    private List<String> ids;
    @Schema(description = "批量启停：true=启用 false=停用")
    private Boolean enabled;
}
