package com.wenqu.ai.vo.protocol;

import java.util.Map;

/** OpenAPI 路径参数条目（schema 为动态小对象）。 */
public record OpenApiParamVo(String name, String in, boolean required, Map<String, Object> schema) {
}
