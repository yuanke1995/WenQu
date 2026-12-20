package com.wenqu.ai.vo.hitl;

import io.swagger.v3.oas.annotations.media.Schema;

/** 工具外溢原文的按行窗口读取结果。 */
@Schema(description = "工具外溢原文（按行窗口读回）")
public record HitlToolOutputLinesVo(
        @Schema(description = "产出该原文的工具名") String tool,
        @Schema(description = "工具当时产出的整份字数") int chars,
        @Schema(description = "盘上这份的字数") int size,
        @Schema(description = "窗口起始行号（1 起；空窗口为 0）") long fromLine,
        @Schema(description = "窗口结束行号（空窗口为 0）") long toLine,
        @Schema(description = "窗口内行数") int lines,
        @Schema(description = "文件总行数") long total,
        @Schema(description = "文件总行数（兼容字段，与 total 同值）") long totalLines,
        @Schema(description = "窗口正文（按行以换行连接）") String content,
        @Schema(description = "命中行前垫了几行上文") int before,
        @Schema(description = "是否属于带外输出") boolean outOfBand) {
}
