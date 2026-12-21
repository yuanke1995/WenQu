package com.wenqu.ai.service.knowledge;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.wenqu.ai.service.document.DocumentAclTags;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import redis.clients.jedis.params.ScanParams;
import redis.clients.jedis.resps.ScanResult;
import redis.clients.jedis.search.Query;

/**
 * 知识库独立向量索引诊断（运维只读）：schema 是否就绪 + 存量向量是否已带库门字段。
 */
@Slf4j
@Component
@RequiredArgsConstructor
final class KbIndexDiagnostics {

    private final KbRedisPool redisPool;
    private final KbIndexSchemaSupport schemaSupport;

    /** 抽样上限：够判断「有无标签」，又不至于把诊断拖慢 */
    private static final int SAMPLE_LIMIT = 200;

    /**
     * 索引诊断（运维用，只读）：某库向量的「schema 是否就绪 + 存量向量是否已带库门字段」。
     *
     * <p>文档级 ACL 不烘焙进索引（检索期按命中块实时查 MySQL），
     * 所以这里查的是<b>库门字段 {@code kbId}</b>而非 ACL 标签。
     * <ul>
     *   <li><b>schemaReady</b>：索引有没有 kbId/docId 可过滤字段 → 决定库门能否下推；</li>
     *   <li><b>docsWithKbIdSampled</b>：抽样里有多少条真带 kbId ——<b>schema 就绪 ≠ 值已回填</b>：</li>
     * </ul>
     * 不区分这两个会误判成「字段齐了=召回就正常」。
     */
    Map<String, Object> diagnose(String kbId) {
        // 与 storeForKb() 对齐：kbId 先 trim。否则调用方传入的空格/换行会被原样拼进索引名，
        // 查到的是「不存在的索引」——hasAllGateFields/ftInfo 全部异常兜底成 false/-1，
        // 返回「schema 未就绪 / 0 文档 / 检查 Redis 权限」的假象，误导运维去 rebuild 或查 Redis ACL。
        String effective = kbId == null ? "" : kbId.trim();
        if (effective.isBlank()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("error", "kbId 为空");
            return out;
        }
        String index = KbVectorStoreRegistry.kbIndexName(effective);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kbId", effective);
        out.put("index", index);
        out.put("aclMode", "late-binding（文档级 ACL 实时查库，向量只存 kbId 库门）");
        out.put("gateFields", "docId,kbId");
        try {
            boolean fieldsReady = schemaSupport.hasAllGateFields(index);
            out.put("schemaReady", fieldsReady);
            out.put("separatorReady", schemaSupport.gateSeparatorOk(index));
            out.put("indexedDocs", countDocs(index, "*"));
            // TAG 字段不支持 {*} 通配（@docId:* 直接 Syntax error），故抽样读 JSON 键判断
            out.put("docsWithKbIdSampled", sampleWithKbId(effective));
            long tagged = out.get("docsWithKbIdSampled") instanceof Long v ? v : -1L;
            out.put("kbGateUsable", fieldsReady && tagged > 0);
            out.put("hint", !fieldsReady
                    ? "索引缺库门可过滤字段：访问该库时会自动 FT.ALTER 热补；持续失败请检查 Redis 权限"
                    : (!schemaSupport.gateSeparatorOk(index)
                        ? "字段缺 SEPARATOR：访问时会自动 DROP 重建 schema（JSON 数据保留）"
                        : (tagged > 0
                            ? "库门下推已生效（文档级 ACL 为晚绑定，无需回填标签）"
                            : "schema 已就绪但存量向量无 kbId，需重建：POST /api/ai/document/rebuild-kb")));
        } catch (Exception e) {
            out.put("error", e.getMessage());
        }
        return out;
    }

    /** 索引内满足条件的文档数（索引不存在或查询失败返回 -1，用 limit(0,0) 只取 total 不取文档） */
    private long countDocs(String index, String queryText) {
        try {
            var r = redisPool.sharedJedis().ftSearch(index,
                    new Query(queryText).limit(0, 0).dialect(2));
            return r.getTotalResults();
        } catch (Exception e) {
            return -1L;
        }
    }

    /**
     * 抽样统计带库门字段 {@code kbId} 的向量数（最多抽 {@value} 条）。
     *
     * @return 抽样中带库门字段的条数；索引不可读返回 -1
     */
    private long sampleWithKbId(String kbId) {
        String prefix = KbVectorStoreRegistry.kbKeyPrefix(kbId);
        long tagged = 0;
        int sampled = 0;
        try {
            // SCAN 游标 + COUNT 限流，避免 KEYS 阻塞主线程（Jedis 6 用 String cursor + isCompleteIteration）
            String cursor = "0";
            do {
                ScanResult<String> res = redisPool.sharedJedis().scan(cursor,
                        new ScanParams().match(prefix + "*").count(200));
                for (String k : res.getResult()) {
                    if (sampled++ >= SAMPLE_LIMIT){ return tagged; }
                    try {
                        Object v = redisPool.sharedJedis().jsonGet(k,
                                redis.clients.jedis.json.Path2.of("$." + DocumentAclTags.FIELD_KB_ID));
                        if (v != null){ tagged++; }
                    } catch (Exception ignored) {
                        // 单条读失败跳过
                    }
                }
                cursor = res.getCursor();
                if (res.isCompleteIteration()){ break; }
            } while (sampled < SAMPLE_LIMIT);
        } catch (Exception e) {
            return -1L;
        }
        return tagged;
    }
}
