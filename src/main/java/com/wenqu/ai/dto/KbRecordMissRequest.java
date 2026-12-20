package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/** 记录试检索未命中请求。 */
@Data
@Schema(description = "记录试检索未命中请求")
public class KbRecordMissRequest {
    @Schema(description = "未命中的问题（≤500 字）")
    private String question;

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("question", question);
        return m;
    }
}
