package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.List;

/** 批量重解析请求体：ids 可空（配合 kbId 按库表格文档筛选）。 */
@Data
@Schema(description = "文档批量重解析请求")
public class DocumentBatchReparseRequest {

    @Schema(description = "要重解析的文档 ID 清单（空且给了 kbId=该库全部表格类文档）")
    private List<String> ids;
    @Schema(description = "限定知识库 ID（给了则只处理该库的 xlsx/csv 文档）")
    private String kbId;
}
