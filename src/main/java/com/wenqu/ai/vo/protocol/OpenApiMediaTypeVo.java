package com.wenqu.ai.vo.protocol;

import java.util.Map;

/** OpenAPI media type 条目（schema 为动态小对象）。 */
public record OpenApiMediaTypeVo(Map<String, Object> schema) {
}
