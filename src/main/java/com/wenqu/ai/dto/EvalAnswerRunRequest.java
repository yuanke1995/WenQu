package com.wenqu.ai.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 启动答案级评测请求。 */
@Schema(description = "启动答案级评测请求")
@Data
public class EvalAnswerRunRequest  {
    @Schema(description = "评测条数（上限 50，省略=10）")
    private Object caseCount;
    @Schema(description = "只评这些用例（空=按 caseCount 随机取）")
    private List<Object> caseIds;
}
