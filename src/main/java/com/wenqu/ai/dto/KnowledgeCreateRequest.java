package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 手动新增知识块请求：标题/正文必填由领域服务校验，docId 可选关联已有文档。 */
@Data
@Schema(description = "新增知识块请求")
public class KnowledgeCreateRequest {

    @Schema(description = "块标题")
    private String title;
    @Schema(description = "块正文")
    private String content;
    @Schema(description = "关联文档 ID（空=手工块，无文档归属）")
    private String docId;
}
