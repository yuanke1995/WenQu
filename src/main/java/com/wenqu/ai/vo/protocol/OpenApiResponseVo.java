package com.wenqu.ai.vo.protocol;

import java.util.Map;
import com.fasterxml.jackson.annotation.JsonInclude;

/** OpenAPI response 条目。 */
public record OpenApiResponseVo(
        String description,
        @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, OpenApiMediaTypeVo> content) {
}
