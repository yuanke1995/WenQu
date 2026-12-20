package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 编辑知识块请求：标题/正文必填与长度由领域服务校验。 */
@Data
@Schema(description = "编辑知识块请求")
public class KnowledgeUpdateRequest {

    @Schema(description = "块标题")
    private String title;
    @Schema(description = "块正文")
    private String content;
}
