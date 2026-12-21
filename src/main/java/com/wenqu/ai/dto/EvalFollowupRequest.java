package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 追问改写评估请求。 */
@Schema(description = "追问改写评估请求")
@Data
public class EvalFollowupRequest  {
    @Schema(description = "要评估的会话 ID（必填）")
    private String sessionId;
    @Schema(description = "最多评估几条（1~20，省略=8）")
    private Object maxCases;
    @Schema(description = "改写所用模型引用（空=不发起改写，只跑基线）")
    private String modelRef;
}
