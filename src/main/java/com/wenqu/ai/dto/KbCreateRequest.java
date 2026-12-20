package com.wenqu.ai.dto;

import lombok.Data;

/** 对外开放创建知识库请求体（字段与网页建库同源）。 */
@Data
public class KbCreateRequest {
    private String name;
    private String description;
    private String embeddingRef;
    private String icon;
    private String queryParams;
    private String parseParams;
    private Object graphEnabled;
    private String graphModelRef;
}
