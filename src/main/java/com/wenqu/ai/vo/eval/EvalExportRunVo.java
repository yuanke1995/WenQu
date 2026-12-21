package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 运行报告导出（前端据 filename/content 下载）。 */
@Schema(description = "运行报告导出（前端据 filename/content 下载）")
public record EvalExportRunVo(
        @Schema(description = "建议的文件名（.csv 或 .md）")
        String filename,
        @Schema(description = "报告全文（CSV 带 BOM；MD 为表格）")
        String content) {
}
