package com.wenqu.ai.dto;

import lombok.Data;

import java.util.List;

/** 对外开放知识检索请求体。 */
@Data
public class KbRetrievalRequest {
    private String query;
    private List<String> knowledgeBaseIds;
    private Integer topK;
    private Double minScore;
}
