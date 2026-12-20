package com.wenqu.ai.dto;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/** 记录试检索未命中请求。 */
@Data
public class KbRecordMissRequest {
    private String question;

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("question", question);
        return m;
    }
}
