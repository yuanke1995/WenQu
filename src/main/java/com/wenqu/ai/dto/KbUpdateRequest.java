package com.wenqu.ai.dto;

import lombok.Getter;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 编辑知识库请求：仅更新出现的字段（显式 null/空串也视为出现，用于清空恢复继承）。 */
@Getter
public class KbUpdateRequest {
    private String name;
    private String description;
    private String icon;
    private String queryParams;
    private String parseParams;
    private String embeddingRef;
    private Object graphEnabled;
    private String graphModelRef;
    private final Set<String> presentKeys = new HashSet<>();

    public void setName(String name) { this.name = name; presentKeys.add("name"); }
    public void setDescription(String description) { this.description = description; presentKeys.add("description"); }
    public void setIcon(String icon) { this.icon = icon; presentKeys.add("icon"); }
    public void setQueryParams(String queryParams) { this.queryParams = queryParams; presentKeys.add("queryParams"); }
    public void setParseParams(String parseParams) { this.parseParams = parseParams; presentKeys.add("parseParams"); }
    public void setEmbeddingRef(String embeddingRef) { this.embeddingRef = embeddingRef; presentKeys.add("embeddingRef"); }
    public void setGraphEnabled(Object graphEnabled) { this.graphEnabled = graphEnabled; presentKeys.add("graphEnabled"); }
    public void setGraphModelRef(String graphModelRef) { this.graphModelRef = graphModelRef; presentKeys.add("graphModelRef"); }

    /** 还原为服务层 Map：只包含请求中真正出现的键，保持「传才改 / 显式 null 清空」语义。 */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (presentKeys.contains("name")) m.put("name", name);
        if (presentKeys.contains("description")) m.put("description", description);
        if (presentKeys.contains("icon")) m.put("icon", icon);
        if (presentKeys.contains("queryParams")) m.put("queryParams", queryParams);
        if (presentKeys.contains("parseParams")) m.put("parseParams", parseParams);
        if (presentKeys.contains("embeddingRef")) m.put("embeddingRef", embeddingRef);
        if (presentKeys.contains("graphEnabled")) m.put("graphEnabled", graphEnabled);
        if (presentKeys.contains("graphModelRef")) m.put("graphModelRef", graphModelRef);
        return m;
    }
}
