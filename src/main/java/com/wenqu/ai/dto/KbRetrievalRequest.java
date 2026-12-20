package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.List;

/** 对外开放知识检索请求体。 */
@Data
@Schema(description = "知识库检索请求（对外 API）")
public class KbRetrievalRequest {
    @Schema(description = "检索问题（必填）")
    private String query;
    @Schema(description = "限定知识库 ID 清单（空=全部可见库）")
    private List<String> knowledgeBaseIds;
    @Schema(description = "返回条数")
    private Integer topK;
    @Schema(description = "最低相关分（低于它的块不返回）")
    private Double minScore;
}
