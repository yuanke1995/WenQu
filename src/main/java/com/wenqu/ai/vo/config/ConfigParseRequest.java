package com.wenqu.ai.vo.config;

import com.wenqu.ai.config.ConfigSchemaService;

import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/** typed getter 兜底链的一次查询参数包：键、解析器、中性值、取值器、schema 与默认值来源。 */
public record ConfigParseRequest<T>(String key, Function<String, T> parser, T neutral,
                                    Function<String, String> getter, ConfigSchemaService schema,
                                    Supplier<Map<String, String>> defaults) {
}
