package com.wenqu.ai.service.knowledge;

import com.alibaba.fastjson2.JSON;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * GraphRAG 三元组编解码协作者：实体归一、类型白名单收敛、LLM 输出 JSON 解析与字段截断。
 *
 * <p>从 {@link GraphRagService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
final class GraphRagTripleCodec {

    /** 实体/谓词长度上限（超长即弃——LLM 偶发输出整段话当实体，直接挡在入库前） */
    static final int MAX_ENTITY_CHARS = 64;
    static final int MAX_PREDICATE_CHARS = 32;

    /** 实体类型白名单：与抽取 prompt、前端图例同口径 */
    private static final Set<String> ENTITY_TYPES = Set.of(
            "人物", "机构", "法规", "概念", "产品", "地点", "时间", "其他");

    private GraphRagTripleCodec() {
    }

    /** 实体归一：去所有空白 + 全角转半角 + 小写。中文实体同一写法的常见变体都收敛到这一个键 */
    static String normalize(String name) {
        if (name == null){ return ""; }
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toCharArray()) {
            if (Character.isWhitespace(c)){ continue; }
            if (c >= 'Ａ' && c <= 'Ｚ'){ c = (char) (c - 'Ａ' + 'A'); }// 全角大写 → 半角// 全角大写 → 半角
            else if (c >= 'ａ' && c <= 'ｚ'){ c = (char) (c - 'ａ' + 'a'); }// 全角小写 → 半角// 全角小写 → 半角
            else if (c >= '０' && c <= '９'){ c = (char) (c - '０' + '0'); }// 全角数字 → 半角// 全角数字 → 半角
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    /** 模型可能给近义类型（组织/公司/法律/系统…）：收敛到 8 个标准类，判断不了归「其他」 */
    static String canonicalType(String raw) {
        String t = str(raw);
        if (t.isEmpty()){ return "其他"; }
        if (ENTITY_TYPES.contains(t)){ return t; }
        String kind = matchKind(t);
        return kind == null ? "其他" : kind;
    }

    /** 近义类型关键词 → 标准类；都不命中返回 null（归「其他」）。 */
    private static String matchKind(String t) {
        if (containsAny(t, "人", "角色")){ return "人物"; }
        if (containsAny(t, "机构", "组织", "公司", "单位", "部门", "团体")){ return "机构"; }
        if (containsAny(t, "法", "条例", "条款", "制度")){ return "法规"; }
        if (containsAny(t, "产品", "系统", "软件", "功能", "组件", "模块")){ return "产品"; }
        if (containsAny(t, "地点", "地区", "城市", "国家", "地址")){ return "地点"; }
        if (containsAny(t, "时间", "日期", "年份")){ return "时间"; }
        if (containsAny(t, "概念", "术语", "指标", "属性")){ return "概念"; }
        return null;
    }

    private static boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)){ return true; }
        }
        return false;
    }

    /**
     * 解析 LLM 输出为三元组：容忍 markdown 代码围栏；每块超出 maxPerChunk 的条目丢弃；
     * 主体/客体/谓词超长或为空的丢弃。解析失败返回空列表（调用方整批记 failed）。
     */
    static List<GraphRagService.RawTriple> parseTriples(String answer, int batchCount, int maxPerChunk) {
        List<GraphRagService.RawTriple> out = new ArrayList<>();
        if (answer == null || answer.isBlank()){ return out; }
        String text = answer.trim();
        int start = text.indexOf('[');
        int end = text.lastIndexOf(']');
        if (start < 0 || end <= start){ return out; }
        try {
            List<Map<String, Object>> arr = JSON.parseArray(text.substring(start, end + 1),
                    (Class<Map<String, Object>>) (Class) Map.class);
            if (arr == null){ return out; }
            Map<Integer, Integer> perChunk = new HashMap<>();
            for (Map<String, Object> m : arr) {
                GraphRagService.RawTriple t = rawFrom(m, perChunk, maxPerChunk);
                if (t != null){ out.add(t); }
            }
        } catch (Exception e) {
            return List.of();   // JSON 解析失败：整批按失败记账
        }
        return out;
    }

    /** 单条 JSON 对象 → RawTriple（非法/超配额返回 null）。 */
    private static GraphRagService.RawTriple rawFrom(Map<String, Object> m, Map<Integer, Integer> perChunk,
                                                     int maxPerChunk) {
        if (m == null){ return null; }
        int chunkIndex = m.get("chunk") instanceof Number n ? n.intValue() : 1;
        String s = str(m.get("s"));
        String p = str(m.get("p"));
        String o = str(m.get("o"));
        if (s.isEmpty() || p.isEmpty() || o.isEmpty()){ return null; }
        if (s.length() > MAX_ENTITY_CHARS
            || o.length() > MAX_ENTITY_CHARS || p.length() > MAX_PREDICATE_CHARS){ return null; }
        int used = perChunk.merge(chunkIndex, 1, Integer::sum);
        if (used > maxPerChunk){ return null; }// 每块配额：超出的直接丢（成本闸）// 每块配额：超出的直接丢（成本闸）
        return new GraphRagService.RawTriple(chunkIndex, s, canonicalType(str(m.get("st"))),
                p, o, canonicalType(str(m.get("ot"))));
    }

    static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
