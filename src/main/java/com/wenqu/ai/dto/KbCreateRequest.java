package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

/** 对外开放创建知识库请求体（字段与网页建库同源）。 */
@Data
@Schema(description = "新建知识库请求")
public class KbCreateRequest {
    @Schema(description = "知识库名称（必填）")
    private String name;
    @Schema(description = "描述")
    private String description;
    @Schema(description = "向量模型引用（必填）")
    private String embeddingRef;
    @Schema(description = "图标：wenqu=品牌标 / emoji / 空=默认")
    private String icon;
    @Schema(description = "检索参数覆盖 JSON（空=跟随库级默认）")
    private String queryParams;
    @Schema(description = "解析参数覆盖 JSON（空=跟随库级默认）")
    private String parseParams;
    @Schema(description = "知识图谱开关：1=开 0=关")
    private Object graphEnabled;
    @Schema(description = "图谱抽取模型引用（空=回落库主默认模型）")
    private String graphModelRef;
}
