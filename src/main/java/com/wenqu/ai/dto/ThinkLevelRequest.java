package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 保存某模型思考档位请求。 */
@Data
@Schema(description = "设置模型思考强度请求")
public class ThinkLevelRequest {
    @Schema(description = "模型引用 providerId/modelId")
    private Object model;
    @Schema(description = "思考强度档位")
    private Object level;
}
