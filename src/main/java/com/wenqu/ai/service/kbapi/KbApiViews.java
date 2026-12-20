package com.wenqu.ai.service.kbapi;

import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.vo.kb.KbRowVo;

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

    public static Map<String, Object> kbBrief(KbRowVo raw) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", raw.id());
        m.put("name", raw.name());
        m.put("description", raw.description());
        m.put("embeddingRef", raw.embeddingRef());
        m.put("docCount", raw.docCount());
        m.put("isDefault", raw.isDefault());
        m.put("createTime", raw.createTime());
        m.put("updateTime", raw.updateTime());
        return m;
    }

    /** 实体 → 列表行视图（对外 API 的 brief 输入，文档数按 0 计）。 */
    public static KbRowVo toMap(KnowledgeBase kb) {
        return KbRowVo.of(kb, 0);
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
