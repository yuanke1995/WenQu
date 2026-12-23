package com.wenqu.ai.vo.protocol;

import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonInclude;

/** OpenAPI operation 条目（security/parameters/requestBody 按存在与否下发）。 */
public record OpenApiOperationVo(
        String operationId,
        String summary,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Map<String, List<String>>> security,
        String description,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<OpenApiParamVo> parameters,
        @JsonInclude(JsonInclude.Include.NON_NULL) OpenApiRequestBodyVo requestBody,
        Map<String, OpenApiResponseVo> responses) {
}
