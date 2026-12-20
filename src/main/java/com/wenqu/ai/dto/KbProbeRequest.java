package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/** 知识库试检索请求。 */
@Data
@Schema(description = "知识库试检索请求")
public class KbProbeRequest {
    @Schema(description = "检索问题（必填，≤2000 字）")
    private String query;
    @Schema(description = "返回条数（1~20，省略=8）")
    private Object topK;
    @Schema(description = "是否重排（省略=true）")
    private Object rerank;

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("query", query);
        m.put("topK", topK);
        m.put("rerank", rerank);
        return m;
    }
}
