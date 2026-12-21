package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 设置评测基线请求。 */
@Schema(description = "设置评测基线请求")
@Data
public class AgentEvalBaselineRequest  {
    @Schema(description = "要设为基线的运行 ID（须是已完成的成功运行）")
    private Object runId;
}
