package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 设置 API Key 能力范围请求。 */
@Schema(description = "更新 API Key 授权范围请求")
@Data
public class ApiKeyScopesRequest  {
    @Schema(description = "新的授权范围码清单（全量替换）")
    private Object scopes;
}
