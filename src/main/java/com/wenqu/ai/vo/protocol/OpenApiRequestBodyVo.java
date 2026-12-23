package com.wenqu.ai.vo.protocol;

import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;

/** OpenAPI requestBody 区块。 */
@Schema(description = "OpenAPI requestBody 区块。")
public record OpenApiRequestBodyVo(
        @Schema(description = "是否必填")
        boolean required,
        @Schema(description = "内容")
        Map<String, OpenApiMediaTypeVo> content
) {
}
