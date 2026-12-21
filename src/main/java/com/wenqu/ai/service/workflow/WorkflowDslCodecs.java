package com.wenqu.ai.service.workflow;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作流 DSL 生成与运行记录的 JSON 解析工具（从 {@link WorkflowService} 抽出）。
 *
 * <p>无状态纯静态：模板拼装的 CSV/坐标/边、运行记录的 JSON 宽解析（空/非法返回空容器不抛）。
 */
public final class WorkflowDslCodecs {

    private WorkflowDslCodecs() {}

    public static List<String> splitCsv(String csv) {
        List<String> out = new ArrayList<>();
        if (csv == null || csv.isBlank()){ return out; }
        for (String part : csv.split(",")) {
            String t = part == null ? "" : part.trim();
            if (!t.isEmpty()){ out.add(t); }
        }
        return out;
    }

    public static Map<String, Object> pos(int col) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("x", 80 + col * 260);
        m.put("y", 180);
        return m;
    }

    public static WorkflowDsl.Edge edge(String from, String to) {
        WorkflowDsl.Edge e = new WorkflowDsl.Edge();
        e.setFrom(from);
        e.setTo(to);
        return e;
    }

    public static Map<String, Object> parseJsonObject(String s) {
        if (s == null || s.isBlank()){ return new LinkedHashMap<>(); }
        try {
            return JSON.parseObject(s);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    public static List<Map<String, Object>> parseTraceList(String s) {
        if (s == null || s.isBlank()){ return new ArrayList<>(); }
        try {
            JSONArray arr = JSON.parseArray(s);
            List<Map<String, Object>> out = new ArrayList<>();
            if (arr != null) {
                for (Object o : arr) {
                    if (o instanceof Map<?, ?> m) {
                        Map<String, Object> t = new LinkedHashMap<>();
                        for (Map.Entry<?, ?> e : m.entrySet()){ t.put(String.valueOf(e.getKey()), e.getValue()); }
                        out.add(t);
                    }
                }
            }
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

}
