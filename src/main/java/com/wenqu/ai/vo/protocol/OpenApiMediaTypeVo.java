package com.wenqu.ai.vo.protocol;

import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;

/** OpenAPI media type 条目（schema 为动态小对象）。 */
@Schema(description = "OpenAPI media type 条目（schema 为动态小对象）。")
public record OpenApiMediaTypeVo(
        @Schema(description = "结构")
        Map<String, Object> schema
) {
}
