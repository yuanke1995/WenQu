package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 检索评估标签治理手动扫描请求。 */
@Schema(description = "标签治理扫描请求")
@Data
public class RetrievalEvalGovernanceScanRequest  {
    @Schema(description = "只扫该知识库的评估集（空=全部）")
    private Object scopeKbId;
}
