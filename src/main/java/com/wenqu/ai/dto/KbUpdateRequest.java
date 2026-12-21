package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import lombok.Getter;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 编辑知识库请求：仅更新出现的字段（显式 null/空串也视为出现，用于清空恢复继承）。 */
@Getter
@Schema(description = "编辑知识库请求（只更新出现过的字段）")
public class KbUpdateRequest {
    @Schema(description = "知识库名称")
    private String name;
    @Schema(description = "描述")
    private String description;
    @Schema(description = "图标")
    private String icon;
    @Schema(description = "检索参数覆盖 JSON")
    private String queryParams;
    @Schema(description = "解析参数覆盖 JSON")
    private String parseParams;
    @Schema(description = "向量模型引用（变更会触发全库重嵌）")
    private String embeddingRef;
    @Schema(description = "知识图谱开关：1=开 0=关")
    private Object graphEnabled;
    @Schema(description = "图谱抽取模型引用")
    private String graphModelRef;
    @Schema(description = "请求体中实际出现的字段名（用于区分「未传」与「传空清除」，由 setter 收集）")
    private final Set<String> presentKeys = new HashSet<>();

    public void setName(String name) { this.name = name;
    presentKeys.add("name");
    }

    public void setDescription(String description) { this.description = description;
    presentKeys.add("description");
    }

    public void setIcon(String icon) { this.icon = icon;
    presentKeys.add("icon");
    }

    public void setQueryParams(String queryParams) { this.queryParams = queryParams;
    presentKeys.add("queryParams");
    }

    public void setParseParams(String parseParams) { this.parseParams = parseParams;
    presentKeys.add("parseParams");
    }

    public void setEmbeddingRef(String embeddingRef) { this.embeddingRef = embeddingRef;
    presentKeys.add("embeddingRef");
    }

    public void setGraphEnabled(Object graphEnabled) { this.graphEnabled = graphEnabled;
    presentKeys.add("graphEnabled");
    }

    public void setGraphModelRef(String graphModelRef) { this.graphModelRef = graphModelRef;
    presentKeys.add("graphModelRef");
    }

    /** 还原为服务层 Map：只包含请求中真正出现的键，保持「传才改 / 显式 null 清空」语义。 */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (presentKeys.contains("name")){ m.put("name", name); }
        if (presentKeys.contains("description")){ m.put("description", description); }
        if (presentKeys.contains("icon")){ m.put("icon", icon); }
        if (presentKeys.contains("queryParams")){ m.put("queryParams", queryParams); }
        if (presentKeys.contains("parseParams")){ m.put("parseParams", parseParams); }
        if (presentKeys.contains("embeddingRef")){ m.put("embeddingRef", embeddingRef); }
        if (presentKeys.contains("graphEnabled")){ m.put("graphEnabled", graphEnabled); }
        if (presentKeys.contains("graphModelRef")){ m.put("graphModelRef", graphModelRef); }
        return m;
    }
}
