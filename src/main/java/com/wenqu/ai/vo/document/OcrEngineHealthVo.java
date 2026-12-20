package com.wenqu.ai.vo.document;

import io.swagger.v3.oas.annotations.media.Schema;

/** 单个 OCR 引擎的健康状态。 */
@Schema(description = "单个 OCR 引擎的健康探测结果")
public record OcrEngineHealthVo(
        @Schema(description = "引擎标识：mineru / pp_structure_v3 / vision") String id,
        @Schema(description = "是否为当前选用的引擎") boolean current,
        @Schema(description = "探测耗时（毫秒）") long costMs,
        @Schema(description = "是否健康可用") boolean healthy,
        @Schema(description = "健康说明或不可用原因") String message) {
}
