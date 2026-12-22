package com.wenqu.ai.vo.document;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

/** OCR 引擎健康总览。 */
@Schema(description = "OCR 引擎健康总览")
public record OcrHealthVo(
        @Schema(description = "当前选用的引擎标识（none=未启用 OCR）") String current,
        @Schema(description = "各引擎的探测结果") List<OcrEngineHealthVo> engines) {
}
