package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 解析引擎可用状态。 */
@Schema(description = "版面解析引擎可用状态")
public record KbParseEngineVo(
        @Schema(description = "引擎标识（parse.ocrEngine 的取值）")
        String id,
        @Schema(description = "引擎显示名")
        String label,
        @Schema(description = "状态：ready=可用 unconfigured=未配置服务地址")
        String status,
        @Schema(description = "状态原因（不可用时说明缺什么）")
        String reason) {
}
