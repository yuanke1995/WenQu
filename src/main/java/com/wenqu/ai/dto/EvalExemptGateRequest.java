package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 人工豁免门禁请求。 */
@Schema(description = "人工豁免门禁请求")
@Data
public class EvalExemptGateRequest  {
    @Schema(description = "豁免原因（≥4 字，≤500 字，会留痕）")
    private String reason;
}
