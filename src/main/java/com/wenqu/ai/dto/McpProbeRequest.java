package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.fasterxml.jackson.annotation.JsonAnySetter;

import java.util.LinkedHashMap;
import java.util.Map;

/** MCP 连通性探测请求（保留 headers 是否显式传入的语义）。 */
@Schema(description = "探测 MCP 服务请求")
public class McpProbeRequest {
    private final Map<String, Object> values = new LinkedHashMap<>();

    @JsonAnySetter
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public Map<String, Object> toMap() {
        return values;
    }

    public void setUrl(Object v) { values.put("url", v); }

    public void setType(Object v) { values.put("type", v); }

    public void setServerId(Object v) { values.put("serverId", v); }

    public void setHeaders(Object v) { values.put("headers", v); }

    public void setMergeHeaders(Object v) { values.put("mergeHeaders", v); }

    public void setRemovedHeaderKeys(Object v) { values.put("removedHeaderKeys", v); }
}
