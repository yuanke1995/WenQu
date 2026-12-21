package com.wenqu.ai.service.agents;

import java.util.ArrayList;
import java.util.List;

/**
 * 智能体配置字段的归一/取值工具（从 {@link AgentService} 抽出）。
 *
 * <p>无状态纯静态：空值归口、字符串/整数取值、逗号串拆分。
 * 智能体身份判定（isDisabled/isPlatformSharedAgent 等公共 API）留在服务类，它们是稳定对外语义。
 */
public final class AgentCodecs {

    private AgentCodecs() {}

    public static List<String> splitIds(String csv) {
        if (csv == null || csv.isBlank()){ return List.of(); }
        List<String> out = new ArrayList<>();
        for (String part : csv.split(",")) {
            String v = part == null ? "" : part.trim();
            if (!v.isEmpty()){ out.add(v); }
        }
        return out;
    }

    public static String norm(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    public static boolean isEmptyish(Object v) {
        if (v == null){ return true; }
        String s = String.valueOf(v).trim();
        return s.isEmpty() || "null".equals(s) || "[]".equals(s) || "{}".equals(s) || "''".equals(s);
    }

    public static String raw(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    public static Integer asInt(Object v) {
        if (v == null){ return null; }
        if (v instanceof Number n){ return n.intValue(); }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()){ return null; }
        try {
            return Integer.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean hasItems(Object v) {
        if (v == null){ return false; }
        if (v instanceof java.util.Collection<?> c){ return !c.isEmpty(); }
        if (v instanceof Object[] a){ return a.length > 0; }
        String s = String.valueOf(v).trim();
        return !s.isEmpty() && !"[]".equals(s) && !"null".equalsIgnoreCase(s);
    }

}
