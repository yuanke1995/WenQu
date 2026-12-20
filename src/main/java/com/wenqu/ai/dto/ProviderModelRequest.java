package com.wenqu.ai.dto;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/** 批量保存供应商模型条目（全量同步语义；字段透传给 ModelEntryMapper）。 */
@Data
public class ProviderModelRequest {
    private String modelId;
    private String displayName;
    private String modelType;
    private Object visionCapable;
    private Object toolCapable;
    private Object thinking;
    private Object reasoningLevels;
    private Object defaultReasoningLevel;
    private Object reasoningParams;
    private Object contextWindow;
    private Object maxOutput;
    private Object enabled;

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("modelId", modelId);
        m.put("displayName", displayName);
        m.put("modelType", modelType);
        m.put("visionCapable", visionCapable);
        m.put("toolCapable", toolCapable);
        m.put("thinking", thinking);
        m.put("reasoningLevels", reasoningLevels);
        m.put("defaultReasoningLevel", defaultReasoningLevel);
        m.put("reasoningParams", reasoningParams);
        m.put("contextWindow", contextWindow);
        m.put("maxOutput", maxOutput);
        m.put("enabled", enabled);
        return m;
    }
}
