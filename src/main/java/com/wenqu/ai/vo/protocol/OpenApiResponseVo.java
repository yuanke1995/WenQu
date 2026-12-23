package com.wenqu.ai.vo.protocol;

import java.util.Map;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** OpenAPI response 条目。 */
@Schema(description = "OpenAPI response 条目。")
public record OpenApiResponseVo(
        @Schema(description = "描述")
        String description,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "内容")
        Map<String, OpenApiMediaTypeVo> content
) {
}
