package com.wenqu.ai.vo.artifact;

import io.swagger.v3.oas.annotations.media.Schema;

/** 产物原文预览（文本类）。 */
@Schema(description = "产物原文预览（文本类）")
public record ArtifactContentVo(
        @Schema(description = "落盘文件名") String filename,
        @Schema(description = "扩展名（不含点）") String ext,
        @Schema(description = "预览形态") String preview,
        @Schema(description = "文件字节数") long size,
        @Schema(description = "单次预览的字节上限") long cap,
        @Schema(description = "是否因超过上限被截断") boolean truncated,
        @Schema(description = "文件正文（截断时只含前 cap 字节）") String content) {
}
