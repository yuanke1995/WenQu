package com.wenqu.ai.vo.config;

import com.wenqu.ai.config.ConfigSchemaService;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/** typed getter 兜底链的一次查询参数包：键、解析器、中性值、取值器、schema 与默认值来源。 */
@Schema(description = "配置项读取兜底链查询参数（内部参数包）")
public record ConfigParseRequest<T>(
        @Schema(description = "配置键") String key,
        @Schema(description = "字符串值解析器") Function<String, T> parser,
        @Schema(description = "解析失败时的中性值") T neutral,
        @Schema(description = "按请求覆盖值优先的取值器") Function<String, String> getter,
        @Schema(description = "配置 schema 服务") ConfigSchemaService schema,
        @Schema(description = "配置默认值来源") Supplier<Map<String, String>> defaults) {
}
