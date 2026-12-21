package com.wenqu.ai.service.knowledge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 实体详情三元组的聚合视图（右栏「按来源文档」「按关系类型」两个分组）。
 *
 * <p>抽成独立类的两个理由：① {@link GraphRagService} 已接近 1200 行上限，聚合是纯函数、
 * 与抽取/入库链路无关，没有理由塞在服务里；② 分组口径（空谓词归「其他」、空来源归
 * 「来源文档不可用」、条数降序同名按字典序）只有这一处定义，前端只做展示，避免两处各写一套规则。</p>
 *
 * <p>入参是 {@code entityDetail} 已拼好的行：每行至少含 {@code predicate / other / otherId /
 * doc / docId / chunkId / chunkIndex}，其中 {@code other} 是关系对端实体名（当前实体在主语位时取
 * 宾语，反之取主语），由调用方按方向算好。</p>
 *
 * @author yuanke
 */
final class GraphTripleGrouper {

    /** 空谓词归入的分组名 */
    static final String OTHER_PREDICATE = "其他";
    /** 来源文档不可用时的分组名（与右栏文案一致） */
    static final String MISSING_DOC = "来源文档不可用";

    private GraphTripleGrouper() {
    }

    /**
     * 按谓词聚合：每组 {@code {predicate, count, facts:[{other, otherId, doc, docId, chunkId, chunkIndex}]}}。
     *
     * @param rows entityDetail 拼好的三元组行
     * @return 按条数降序、同数按谓词字典序排列的组
     */
    static List<Map<String, Object>> byPredicate(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> buckets = bucketize(rows, r -> {
            String pred = str(r.get("predicate"));
            return pred.isEmpty() ? OTHER_PREDICATE : pred;
        });
        List<Map<String, Object>> groups = new ArrayList<>();
        buckets.forEach((predicate, list) -> {
            List<Map<String, Object>> facts = new ArrayList<>();
            for (Map<String, Object> r : list) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("other", str(r.get("other")));
                f.put("otherId", r.get("otherId"));
                f.put("doc", r.get("doc"));
                f.put("docId", r.get("docId"));
                f.put("chunkId", r.get("chunkId"));
                f.put("chunkIndex", r.get("chunkIndex"));
                facts.add(f);
            }
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("predicate", predicate);
            g.put("count", list.size());
            g.put("facts", facts);
            groups.add(g);
        });
        groups.sort(descThenBy("count", "predicate"));
        return groups;
    }

    /**
     * 按来源文档聚合：每组 {@code {doc, docId, count, facts:[{predicate, other, otherId, chunkId, chunkIndex}]}}。
     *
     * @param rows entityDetail 拼好的三元组行
     * @return 按条数降序、同数按文档名字典序排列的组
     */
    static List<Map<String, Object>> byDoc(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> buckets = bucketize(rows, r -> {
            String doc = str(r.get("doc"));
            return doc.isEmpty() ? MISSING_DOC : doc;
        });
        List<Map<String, Object>> groups = new ArrayList<>();
        buckets.forEach((doc, list) -> {
            List<Map<String, Object>> facts = new ArrayList<>();
            for (Map<String, Object> r : list) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("predicate", str(r.get("predicate")));
                f.put("other", str(r.get("other")));
                f.put("otherId", r.get("otherId"));
                f.put("chunkId", r.get("chunkId"));
                f.put("chunkIndex", r.get("chunkIndex"));
                facts.add(f);
            }
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("doc", doc);
            g.put("docId", list.get(0).get("docId"));
            g.put("count", list.size());
            g.put("facts", facts);
            groups.add(g);
        });
        groups.sort(descThenBy("count", "doc"));
        return groups;
    }

    /** 按 key 函数把行分桶，保持首次出现顺序（后续排序会重排，这里只保证可预期） */
    private static Map<String, List<Map<String, Object>>> bucketize(
            List<Map<String, Object>> rows, java.util.function.Function<Map<String, Object>, String> keyOf) {
        Map<String, List<Map<String, Object>>> buckets = new LinkedHashMap<>();
        if (rows == null){ return buckets; }
        for (Map<String, Object> r : rows) {
            buckets.computeIfAbsent(keyOf.apply(r), k -> new ArrayList<>()).add(r);
        }
        return buckets;
    }

    /** 组排序：条数降序 → 名称升序（同数时顺序稳定，刷新不会跳） */
    private static Comparator<Map<String, Object>> descThenBy(String countKey, String nameKey) {
        return Comparator.<Map<String, Object>>comparingInt(g -> ((Number) g.get(countKey)).intValue())
                .reversed()
                .thenComparing(g -> (String) g.get(nameKey));
    }

    /** 空值安全的字符串取值（分组键与展示字段共用） */
    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
