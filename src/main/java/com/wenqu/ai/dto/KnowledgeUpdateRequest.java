package com.wenqu.ai.dto;

import lombok.Data;

/** 编辑知识块请求：标题/正文必填与长度由领域服务校验。 */
@Data
public class KnowledgeUpdateRequest {

    private String title;
    private String content;
}
