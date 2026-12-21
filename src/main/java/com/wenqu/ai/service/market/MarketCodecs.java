package com.wenqu.ai.service.market;

import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.MarketInstall;
import com.wenqu.ai.model.MarketItem;
import com.wenqu.ai.model.MarketVersion;
import com.wenqu.ai.util.McpServerRules;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 市场条目的纯编解码/判定工具（从 {@link MarketService} 抽出）。
 *
 * <p>无状态、无 IO：排序白名单、关键词匹配、更新判定、版本视图、字段归一/校验。
 * 放在这里的唯一目的是让这些口径可被独立核对，不被 MarketService 的装配与事务代码淹没。
 */
public final class MarketCodecs {

    private MarketCodecs() {}

    /** 版本号上限（与 c_ai_market_item.version 列宽对齐）。 */
    public static final int MAX_VERSION = 32;

    public static String sortColumn(String sort) {
        return "install_count".equalsIgnoreCase(sort == null ? "" : sort.trim())
                ? "install_count" : "update_time";
    }

    public static boolean matchesKeyword(MarketItem item, String lowerKeyword) {
        String name = item.getName() == null ? "" : item.getName().toLowerCase(Locale.ROOT);
        String summary = item.getSummary() == null ? "" : item.getSummary().toLowerCase(Locale.ROOT);
        String tags = item.getTags() == null ? "" : item.getTags().toLowerCase(Locale.ROOT);
        return name.contains(lowerKeyword) || summary.contains(lowerKeyword) || tags.contains(lowerKeyword);
    }

    public static boolean isUpdatable(MarketItem item, MarketInstall rec) {
        return MarketItem.STATUS_ONLINE.equals(item.getStatus())
                && !MarketItem.TYPE_MCP.equals(item.getItemType())
                && hasUpdate(item, rec);
    }

    public static boolean hasUpdate(MarketItem item, MarketInstall rec) {
        if (rec == null){ return false; }
        String curHash = normalizeHash(item.getContentHash());
        String insHash = normalizeHash(rec.getContentHash());
        if (curHash != null && insHash != null){ return !curHash.equals(insHash); }
        return !Objects.equals(item.getVersion(), rec.getVersion());
    }

    public static List<Map<String, Object>> versionMaps(List<MarketVersion> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (MarketVersion v : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("version", v.getVersion());
            m.put("releaseNote", v.getReleaseNote());
            m.put("createTime", v.getCreateTime() == null ? null : v.getCreateTime().toString());
            out.add(m);
        }
        return out;
    }

    public static String mcpState(String name, String url, Map<String, String> mineUrlByName, int mineCount) {
        String owned = mineUrlByName.get(name);
        if (owned != null){ return url.equals(owned) ? "installed" : "name_conflict"; }
        if (mineCount >= McpServerRules.MAX_SERVERS_PER_USER){ return "quota_full"; }
        return "installable";
    }

    public static String normalizeType(String raw) {
        String t = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (t) {
            case "", MarketItem.TYPE_SKILL -> MarketItem.TYPE_SKILL;
            case MarketItem.TYPE_AGENT -> MarketItem.TYPE_AGENT;
            case MarketItem.TYPE_WORKFLOW -> MarketItem.TYPE_WORKFLOW;
            default -> throw new BizException("暂不支持该物品类型：" + raw + "（可选 skill / agent / workflow）");
        };
    }

    public static List<String> splitCsv(String raw) {
        if (raw == null || raw.isBlank()){ return List.of(); }
        List<String> out = new ArrayList<>();
        for (String part : raw.split("[,，\\s]+")) {
            String v = part.trim();
            if (!v.isEmpty()){ out.add(v); }
        }
        return out;
    }

    public static String str(JSONObject o, String key) {
        if (o == null){ return null; }
        Object v = o.get(key);
        return v == null ? null : String.valueOf(v);
    }

    public static String str(Map<String, Object> body, String key) {
        if (body == null){ return null; }
        Object v = body.get(key);
        return v == null ? null : String.valueOf(v);
    }

    public static String normalizeTags(String raw) {
        if (raw == null || raw.isBlank()){ return ""; }
        Set<String> out = new LinkedHashSet<>();
        for (String part : raw.split("[,，、\\s]+")) {
            String t = part.trim();
            if (t.isEmpty()){ continue; }
            if (t.length() > 32){ throw new BizException("单个标签过长（最多 32 字）：" + t); }
            out.add(t);
        }
        String joined = String.join(",", out);
        if (joined.length() > 256){ throw new BizException("标签过多（总计最多 256 字）"); }
        return joined;
    }

    public static String clean(String raw, int max, String label) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()){ throw new BizException("缺少" + label); }
        if (v.length() > max){ throw new BizException(label + "过长（最多 " + max + " 字）"); }
        return v;
    }

    public static String normalizeHash(String h) {
        return h == null || h.isBlank() ? null : h.trim();
    }

    public static String sha256Of(byte[] bytes) {
        try {
            return com.wenqu.ai.util.Hashes.sha256Hex(bytes);
        } catch (Exception e) {
            throw new BizException("计算物品指纹失败：" + e.getMessage());
        }
    }

}
