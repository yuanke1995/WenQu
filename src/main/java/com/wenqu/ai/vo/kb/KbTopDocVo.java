package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 单库洞察的 Top 命中文档。 */
@Schema(description = "单库洞察的 Top 命中文档")
public record KbTopDocVo(
        @Schema(description = "文档 ID")
        String docId,
        @Schema(description = "文档文件名")
        String docName,
        @Schema(description = "统计期内命中次数")
        long count) {
}
