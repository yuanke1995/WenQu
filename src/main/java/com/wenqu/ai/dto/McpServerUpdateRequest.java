package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fasterxml.jackson.annotation.JsonAnySetter;

import java.util.LinkedHashMap;
import java.util.Map;

/** 编辑 MCP 服务请求（保留字段出现语义，供原有 Map 更新链路使用）。 */
@Schema(description = "更新 MCP 服务请求")
public class McpServerUpdateRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public Map<String, Object> toMap() {
        return values;
    }

    public void setName(Object v) { values.put("name", v); }

    public void setUrl(Object v) { values.put("url", v); }

    public void setType(Object v) { values.put("type", v); }

    public void setEnabled(Object v) { values.put("enabled", v); }

    public void setHeaders(Object v) { values.put("headers", v); }

    public void setClearHeaders(Object v) { values.put("clearHeaders", v); }

    public void setMergeHeaders(Object v) { values.put("mergeHeaders", v); }

    public void setRemovedHeaderKeys(Object v) { values.put("removedHeaderKeys", v); }
}
