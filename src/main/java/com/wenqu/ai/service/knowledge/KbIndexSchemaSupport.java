package com.wenqu.ai.service.knowledge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.vectorstore.redis.RedisVectorStore;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.agents.DynamicEmbeddingModel;
import com.wenqu.ai.service.document.DocumentAclTags;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import redis.clients.jedis.search.FTCreateParams;
import redis.clients.jedis.search.IndexDataType;
import redis.clients.jedis.search.schemafields.SchemaField;
import redis.clients.jedis.search.schemafields.TagField;
import redis.clients.jedis.search.schemafields.TextField;
import redis.clients.jedis.search.schemafields.VectorField;

/**
 * KB 独立向量索引的 schema 检查、热补、重建与维度解析（零网络调用优先）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
final class KbIndexSchemaSupport {

    private final KbRedisPool redisPool;
    private final KnowledgeBaseMapper kbMapper;
    private final DynamicEmbeddingModel embeddingModel;

    /**
     * 热补存量索引的可过滤字段（FT.ALTER SCHEMA ADD）。
     * <p>本方法把「字段缺失」与「SEPARATOR 不对」都视为需处理：
     * 字段缺失 → 逐个 ftAlter 补（带正确 SEPARATOR）；
     * 字段在但 SEPARATOR 不对 → 只能 DROP 索引重建（不带 DD 时 JSON 向量数据不丢）。
     */
    void ensureKbGateSchema(String kbId) {
        String index = KbVectorStoreRegistry.kbIndexName(kbId);
        try {
            // 先查字段是否齐备：已齐备直接返回，避免每次访问都打一次 ALTER（ALTER 会触发索引重建，代价不小）
            if (hasAllGateFields(index)){ return; }
            Set<String> existing = existingGateFieldNames(index);
            // 分支1：字段已存在但 SEPARATOR 不对 —— ftAlter 改不了已有字段属性（报 Duplicate 无效果），
            //        只能 DROP 后由本类用带 SEPARATOR 的 schema 重建（JSON 数据不丢）
            boolean separatorWrong = !existing.isEmpty() && !gateSeparatorOk(index);
            if (separatorWrong) {
                log.warn("[KB-VEC] 索引 {} 的库门字段缺 SEPARATOR（Spring AI 建索引时不会设置）→ 重建 schema", index);
                if (recreateIndexWithGateSchema(kbId, index)){ return; }
                // 重建失败：继续走补字段（至少让字段存在，单值标签可用）
            }
            // 分支2：字段缺失 —— ftAlter 遇到已存在字段会整条失败，必须逐个补
            for (RedisVectorStore.MetadataField mf : DocumentAclTags.METADATA_FIELDS) {
                if (existing.contains(mf.name())){ continue; }
                try {
                    redisPool.sharedJedis().ftAlter(index, List.of(gateTagField(mf.name())));
                    log.info("[KB-VEC] 索引 {} 已热补库门字段 {}", index, mf.name());
                } catch (Exception e) {
                    // 单字段失败不阻断其余字段（并发的另一实例可能刚补上同一字段）
                    log.warn("[KB-VEC] 索引 {} 补字段 {} 失败（可能已被其它实例补上）: {}",
                            index, mf.name(), e.getMessage());
                }
            }
            log.info("[KB-VEC] 索引 {} 库门可过滤字段已就绪（存量向量待重建后才带 kbId）", index);
        } catch (Exception e) {
            // fail-loud：schema 补失败不静默——检索期下推会拿不到字段，召回会掉。
            log.error("[FAIL-LOUD] 索引 {} 热补库门字段失败，本库将只走事后过滤（召回率下降但不会越权）: {}",
                    index, e.getMessage());
        }
    }

    /** 库门字段的 TagField 定义：{@code $.name AS name TAG SEPARATOR ","}。 */
    private SchemaField gateTagField(String name) {
        return TagField.of("$." + name)
                .as(name)
                .separator(DocumentAclTags.MULTI_VALUE_SEPARATOR.charAt(0));
    }

    /**
     * DROP 索引后用<b>带 SEPARATOR 的 schema</b> 重建（JSON 向量数据保留，仅重建 schema 与倒排）。
     *
     * @return true=重建成功；false=失败（调用方退回补字段路径）
     */
    private boolean recreateIndexWithGateSchema(String kbId, String index) {
        try {
            KnowledgeBase kb = kbMapper.selectById(kbId);
            if (kb == null || kb.getEmbeddingRef() == null || kb.getEmbeddingRef().isBlank()) {
                log.warn("[KB-VEC] 知识库 {} 无向量模型绑定，跳过 schema 重建", kbId);
                return false;
            }
            // 维度取自当前模型绑定（重建 schema 必须与向量实际维度一致，否则倒排建不起来）。
            // 优先用库级登记维度（重嵌成功时已回写），其次索引 schema 真值，两者都无才远程探测
            // ——与 build() 同一套取维度口径，避免「重建 schema」这个后台动作又去打 embedding 网关。
            int dim = resolveDimension(kbId, index, kb.getEmbeddingRef());
            if (dim <= 0) {
                log.warn("[KB-VEC] 知识库 {} 向量模型维度探测失败（{}），跳过 schema 重建", kbId, dim);
                return false;
            }
            redisPool.sharedJedis().ftDropIndex(index); // 不带 DD：保留 JSON 数据
            List<SchemaField> fields = new ArrayList<>();
            fields.add(TextField.of("$.content").as("content").weight(1.0));
            Map<String, Object> vecAttrs = new HashMap<>();
            vecAttrs.put("DIM", dim);
            vecAttrs.put("DISTANCE_METRIC", "COSINE");
            vecAttrs.put("TYPE", "FLOAT32");
            fields.add(VectorField.builder()
                    .fieldName("$.embedding")
                    .algorithm(VectorField.VectorAlgorithm.HNSW)
                    .attributes(vecAttrs)
                    .as("embedding")
                    .build());
            for (RedisVectorStore.MetadataField mf : DocumentAclTags.METADATA_FIELDS) {
                fields.add(gateTagField(mf.name()));
            }
            String resp = redisPool.sharedJedis().ftCreate(index,
                    FTCreateParams.createParams()
                            .on(IndexDataType.JSON)
                            .addPrefix(KbVectorStoreRegistry.kbKeyPrefix(kbId)),
                    fields);
            if (!"OK".equals(resp)) {
                log.error("[FAIL-LOUD] 索引 {} 重建 schema 返回 {}", index, resp);
                return false;
            }
            log.info("[KB-VEC] 索引 {} 已用带 SEPARATOR 的 schema 重建（JSON 向量数据保留，无需重新嵌入）", index);
            return true;
        } catch (Exception e) {
            log.error("[FAIL-LOUD] 索引 {} 重建 schema 失败: {}", index, e.getMessage());
            return false;
        }
    }

    /**
     * 索引中<b>已存在的库门字段</b>是否都带正确 SEPARATOR。
     */
    boolean gateSeparatorOk(String index) {
        try {
            Map<String, Object> info = redisPool.sharedJedis().ftInfo(index);
            if (info == null || !(info.get("attributes") instanceof List<?> attrs)){ return true; }
            for (Object o : attrs) {
                if (!(o instanceof List<?> pairs)){ continue; }
                String attrName = null;
                String separator = null;
                for (int i = 0; i + 1 < pairs.size(); i += 2) {
                    String key = String.valueOf(pairs.get(i));
                    if ("attribute".equals(key)){ attrName = String.valueOf(pairs.get(i + 1)); }
                    else if ("SEPARATOR".equals(key)){ separator = String.valueOf(pairs.get(i + 1)); }
                }
                if (attrName == null){ continue; }
                boolean isGateField = false;
                for (RedisVectorStore.MetadataField mf : DocumentAclTags.METADATA_FIELDS) {
                    if (mf.name().equals(attrName)) { isGateField = true;
                    break;
                    }
                }
                if (isGateField && !DocumentAclTags.MULTI_VALUE_SEPARATOR.equals(separator)){ return false; }
            }
            return true;
        } catch (Exception e) {
            return true; // 读不到就不动 schema（ftAlter 补字段路径更保守）
        }
    }

    /** 索引中已存在的库门字段名集合（读不到时返回空集 → 逐个补，补已存在的会报错但被忽略） */
    private Set<String> existingGateFieldNames(String index) {
        Set<String> names = new HashSet<>();
        try {
            Map<String, Object> info = redisPool.sharedJedis().ftInfo(index);
            if (info == null || !(info.get("attributes") instanceof List<?> attrs)){ return names; }
            for (Object o : attrs) {
                if (!(o instanceof List<?> pairs)){ continue; }
                for (int i = 0; i + 1 < pairs.size(); i += 2) {
                    if ("attribute".equals(String.valueOf(pairs.get(i)))) {
                        names.add(String.valueOf(pairs.get(i + 1)));
                        break;
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[KB-VEC] 读取索引 {} schema 失败，按「无既有字段」处理: {}", index, e.getMessage());
        }
        return names;
    }

    /** 索引 schema 是否已含全部库门可过滤字段<b>且 SEPARATOR 正确</b>（齐备则无需 ALTER）。 */
    boolean hasAllGateFields(String index) {
        try {
            Map<String, Object> info = redisPool.sharedJedis().ftInfo(index);
            if (info == null || !(info.get("attributes") instanceof List<?> attrs)){ return false; }
            // 字段名 → 该字段的 SEPARATOR（未声明时 Redis 返回字符串 "N/A"）
            Map<String, String> separators = new HashMap<>();
            for (Object o : attrs) {
                if (!(o instanceof List<?> pairs)){ continue; }
                String attrName = null;
                String separator = null;
                for (int i = 0; i + 1 < pairs.size(); i += 2) {
                    String key = String.valueOf(pairs.get(i));
                    if ("attribute".equals(key)){ attrName = String.valueOf(pairs.get(i + 1)); }
                    else if ("SEPARATOR".equals(key)){ separator = String.valueOf(pairs.get(i + 1)); }
                }
                if (attrName != null){ separators.put(attrName, separator); }
            }
            for (RedisVectorStore.MetadataField mf : DocumentAclTags.METADATA_FIELDS) {
                // 字段缺失 → 需补；SEPARATOR 不是逗号 → 多值标签无法按值命中，同样视为需补
                if (!DocumentAclTags.MULTI_VALUE_SEPARATOR.equals(separators.get(mf.name()))){ return false; }
            }
            return true;
        } catch (Exception e) {
            log.debug("[KB-VEC] 读取索引 {} schema 失败，按「需补字段」处理: {}", index, e.getMessage());
            return false;
        }
    }

    /**
     * 解析某库向量维度（<b>零网络调用优先</b>）：库级登记 → 索引 schema 真值 → 远程探测。
     */
    private int resolveDimension(String kbId, String index, String ref) {
        int registered = registeredDimension(kbId);
        if (registered > 0){ return registered; }
        int local = indexDimension(index);
        if (local > 0){ return local; }
        return embeddingModel.forRef(ref).dimensions();
    }

    /**
     * 库级登记维度（{@code c_ai_knowledge_base.embedding_dimensions}），未登记返回 -1。
     */
    int registeredDimension(String kbId) {
        try {
            KnowledgeBase row = kbMapper.selectById(kbId);
            if (row == null || row.getEmbeddingDimensions() == null || row.getEmbeddingDimensions() <= 0){ return -1; }
            return row.getEmbeddingDimensions();
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * 读索引 schema 里 vector 字段的 <b>DIM</b>（本地真值，索引不存在/读不到返回 -1）。
     */
    int indexDimension(String index) {
        try {
            Map<String, Object> info = redisPool.sharedJedis().ftInfo(index);
            if (info == null || !(info.get("attributes") instanceof List<?> attrs)){ return -1; }
            for (Object o : attrs) {
                if (!(o instanceof List<?> pairs)){ continue; }
                boolean isVectorField = false;
                Integer dim = null;
                for (int i = 0; i + 1 < pairs.size(); i += 2) {
                    String key = String.valueOf(pairs.get(i));
                    if ("attribute".equals(key)){ isVectorField = "embedding"
                        .equals(String.valueOf(pairs.get(i + 1))); }
                    else if ("dim".equals(key)) {
                        try {
                            dim = Integer.parseInt(String.valueOf(pairs.get(i + 1)));
                        } catch (NumberFormatException ignored) {
                            // 非数值 dim 视为读不到
                        }
                    }
                }
                if (isVectorField && dim != null){ return dim; }
            }
            return -1;
        } catch (Exception e) {
            // 索引不存在（首次建库）或读失败 → 返回 -1，由调用方回落远程探测
            return -1;
        }
    }
}
