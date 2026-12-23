package com.wenqu.ai.vo.protocol;

import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;

/** OpenAPI 路径参数条目（schema 为动态小对象）。 */
@Schema(description = "OpenAPI 路径参数条目（schema 为动态小对象）。")
public record OpenApiParamVo(
        @Schema(description = "名称")
        String name,
        @Schema(description = "参数位置")
        String in,
        @Schema(description = "是否必填")
        boolean required,
        @Schema(description = "结构")
        Map<String, Object> schema
) {
}
