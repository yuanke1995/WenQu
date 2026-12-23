package com.wenqu.ai.vo.protocol;

import java.util.Map;

/** OpenAPI requestBody 区块。 */
public record OpenApiRequestBodyVo(boolean required, Map<String, OpenApiMediaTypeVo> content) {
}
