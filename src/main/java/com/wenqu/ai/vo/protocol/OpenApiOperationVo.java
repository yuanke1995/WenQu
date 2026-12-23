package com.wenqu.ai.vo.protocol;

import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** OpenAPI operation 条目（security/parameters/requestBody 按存在与否下发）。 */
@Schema(description = "OpenAPI operation 条目（security/parameters/requestBody 按存在与否下发）。")
public record OpenApiOperationVo(
        @Schema(description = "操作 ID")
        String operationId,
        @Schema(description = "摘要")
        String summary,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "鉴权方案")
        List<Map<String, List<String>>> security,
        @Schema(description = "描述")
        String description,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "参数")
        List<OpenApiParamVo> parameters,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "请求体")
        OpenApiRequestBodyVo requestBody,
        @Schema(description = "响应")
        Map<String, OpenApiResponseVo> responses
) {
}
