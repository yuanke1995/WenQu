package com.wenqu.ai.dto;

import lombok.Data;

/** 手动新增知识块请求：标题/正文必填由领域服务校验，docId 可选关联已有文档。 */
@Data
public class KnowledgeCreateRequest {

    private String title;
    private String content;
    private String docId;
}
