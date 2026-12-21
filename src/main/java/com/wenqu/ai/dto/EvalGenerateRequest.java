package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 生成评估集请求。 */
@Schema(description = "生成评估集请求")
@Data
public class EvalGenerateRequest  {
    @Schema(description = "最多生成几条用例（1~500，省略=100）")
    private Object maxCases;
    @Schema(description = "只保留该知识库的期望块（空=全库）")
    private String scopeKbId;
}
