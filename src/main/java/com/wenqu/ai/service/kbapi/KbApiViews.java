package com.wenqu.ai.service.kbapi;

import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 知识库对外 API 精简视图装配（只给集成需要的字段）。
 *
 * @author yuanke
 */
public final class KbApiViews {

    private KbApiViews() {
    }

    public static Map<String, Object> kbBrief(Map<String, Object> raw) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", raw.get("id"));
        m.put("name", raw.get("name"));
        m.put("description", raw.get("description"));
        m.put("embeddingRef", raw.get("embeddingRef"));
        m.put("docCount", raw.get("docCount"));
        m.put("isDefault", raw.get("isDefault"));
        m.put("createTime", raw.get("createTime"));
        m.put("updateTime", raw.get("updateTime"));
        return m;
    }

    public static Map<String, Object> toMap(KnowledgeBase kb) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", kb.getId());
        m.put("name", kb.getName());
        m.put("description", kb.getDescription());
        m.put("embeddingRef", kb.getEmbeddingRef());
        m.put("isDefault", kb.getIsDefault());
        m.put("builtin", kb.getBuiltin());
        m.put("createTime", kb.getCreateTime());
        m.put("updateTime", kb.getUpdateTime());
        return m;
    }

    public static Map<String, Object> docBrief(AiDocument d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("kbId", d.getKbId());
        m.put("fileName", d.getFileName());
        m.put("fileType", d.getFileType());
        m.put("status", d.getStatus());
        m.put("statusText", statusText(d.getStatus()));
        m.put("chunkCount", d.getChunkCount());
        m.put("parseProgress", d.getParseProgress());
        m.put("parseDesc", d.getParseDesc());
        m.put("failReason", d.getFailReason());
        m.put("fileSize", d.getFileSize());
        m.put("description", d.getDescription());
        m.put("tags", d.getTags());
        m.put("version", d.getVersion());
        m.put("createTime", d.getCreateTime());
        m.put("updateTime", d.getUpdateTime());
        return m;
    }

    private static String statusText(Integer status) {
        if (status == null) {
            return "未知";
        }
        return switch (status) {
            case 0 -> "生效";
            case 1 -> "已弃用";
            case 2 -> "解析中";
            case 3 -> "解析失败";
            default -> "未知";
        };
    }
}
