package com.wenqu.ai.service.knowledge;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.redis.RedisVectorStore;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.agents.DynamicEmbeddingModel;
import com.wenqu.ai.service.document.DocumentAclTags;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 知识库向量存储注册中心：按知识库路由 VectorStore（per-KB 向量模型绑定的核心）。
 * <p>
 * 每个库必须绑定自己的向量模型（必须是可解析的供应商引用）：懒创建独立
 * RedisVectorStore——独立索引 {@code wenqu-kb-{kbId}}、独立 key 前缀 {@code ai:chunkkb-{kbId}:}、
 * 独立维度 schema、向量化客户端为该库绑定的模型（{@link DynamicEmbeddingModel#forRef}）。
 * 不设全局共享向量索引（{@code spring.ai.vectorstore.type=none}），各库索引彼此独立。
 * <p>
 * 维度一致性约束因此从"全库"收缩到"单库"：同库所有块同一向量模型；换模型触发本库重嵌入
 * （{@code DocumentService.reembedKbAsync}）。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KbVectorStoreRegistry {

    /**
     * 知识库表（<b>刻意直连 Mapper，不注入 {@link KnowledgeBaseService}</b>）。
     *
     * <p><b>为什么</b>：删库要级联清理向量索引，故KnowledgeBaseService 依赖本类；
     * 若本类再依赖 KnowledgeBaseService 就成<b>循环依赖</b>，Spring Boot 2.6+ 默认禁止
     * （启动直接失败：Relying upon circular references is discouraged）。
     * 本类只用到「按 id 取库」与「列出绑了向量模型的库」两个查询，纯数据访问，
     * 直连 Mapper 无行为差异且打断环——低层依赖高层的 Mapper，而不是反过来依赖它的 Service。
     */
    private final KnowledgeBaseMapper kbMapper;
    private final DynamicEmbeddingModel embeddingModel;
    private final KbRedisPool redisPool;
    private final KbIndexSchemaSupport schemaSupport;
    private final KbIndexDiagnostics diagnostics;

    /** kbId → 独立向量库实例（懒创建；KB 切换向量模型时由 evict 移除重建） */
    private final Map<String, RedisVectorStore> byKb = new ConcurrentHashMap<>();

    /**
     * 按知识库路由向量库：每个库都按自己的绑定模型路由独立索引。
     * kbId 空 → fail-loud：文档归属必填，走到这里说明上游传了空库，
     * 悄悄落到「某个默认库」会写错索引（默认库已每用户化，此处也无从解析归属）。
     */
    public VectorStore storeForKb(String kbId) {
        if (kbId == null || kbId.isBlank()) {
            throw new IllegalStateException("文档未挂任何知识库（kbId 为空），无法路由向量库；请检查该文档的 kb_id 数据");
        }
        String effective = kbId.trim();
        RedisVectorStore custom = byKb.get(effective);
        if (custom != null){ return custom; }
        KnowledgeBase kb = (effective == null || effective.isBlank()) ? null : kbMapper.selectById(effective);
        if (kb == null || kb.getEmbeddingRef() == null || kb.getEmbeddingRef().isBlank()) {
            // 历史空绑定不再自动回填；走到这里说明向量模型未绑定，fail-loud 暴露而不是悄悄写错索引
            throw new IllegalStateException("知识库 " + effective + " 未绑定向量模型，无法路由向量库（请在知识库管理中绑定）");
        }
        return byKb.computeIfAbsent(effective, id -> build(kb));
    }

    /** KB 切换/清空向量模型后调用：移除旧实例（下次访问按新 ref 重建）；返回被移除的实例（可能 null） */
    public RedisVectorStore remove(String kbId) {
        return kbId == null ? null : byKb.remove(kbId);
    }

    /** KB 独立向量索引名前缀（RediSearch 索引名） */
    public static final String KB_INDEX_PREFIX = "wenqu-kb-";
    /** KB 向量 JSON 键前缀（刻意与索引名前缀不同源：改名只换索引名，存量向量键不动） */
    public static final String KB_KEY_PREFIX = "ai:chunkkb-";

    /** KB 独立索引名（与 build 一致；DROP 旧索引用） */
    public static String kbIndexName(String kbId) {
        return KB_INDEX_PREFIX + kbId;
    }

    /** KB 独立向量键前缀（含末尾冒号） */
    public static String kbKeyPrefix(String kbId) {
        return KB_KEY_PREFIX + kbId + ":";
    }

    /**
     * 索引诊断（运维用，只读）：某库向量的「schema 是否就绪 + 存量向量是否已带库门字段」。
     * 不区分这两个会误判成「字段齐了=召回就正常」。
     */
    public Map<String, Object> diagnose(String kbId) {
        return diagnostics.diagnose(kbId);
    }

    /** DROP 该 KB 的独立索引（连数据删除——旧模型向量全部作废，用于按库重嵌/清空绑定）；索引不存在时忽略 */
    public void dropKbIndex(String kbId) {
        if (kbId == null || kbId.isBlank()){ return; }
        remove(kbId);
        try {
            redisPool.sharedJedis().ftDropIndexDD(kbIndexName(kbId));
            log.info("[KB-VEC] 知识库 {} 独立向量索引已删除（含旧向量数据）", kbId);
        } catch (Exception e) {
            log.info("[KB-VEC] 知识库 {} 独立向量索引不存在或删除失败（可忽略）: {}", kbId, e.getMessage());
        }
    }

    /** 当前全部独立（自定义向量模型）向量库——无 scope 的全库检索按此展开；全局库由调用方并入 */
    public List<KnowledgeBase> customKbs() {
        return kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getDeleted, 0)
                .isNotNull(KnowledgeBase::getEmbeddingRef)
                .ne(KnowledgeBase::getEmbeddingRef, ""));
    }

    private RedisVectorStore build(KnowledgeBase kb) {
        String kbId = kb.getId();
        String index = kbIndexName(kbId);
        log.info("[KB-VEC] 为知识库「{}」构建独立向量索引: index={}, prefix={}, 模型={}",
                kb.getName(), index, kbKeyPrefix(kbId), kb.getEmbeddingRef());
        // 维度来源包一层本地真值：见 LocalDimensionEmbeddingModel 的类注释——不包的话
        // RedisVectorStore 建埋点上下文时会远程探维度，把「删向量」绑到 embedding 服务可用性上
        // （额度耗尽即删不掉文档）；且只有「索引 schema」一级不够，启动清文档时索引尚未建立，
        // 必须再接库级登记维度才能做到零网络调用。
        EmbeddingModel model =
                new LocalDimensionEmbeddingModel(embeddingModel.forRef(kb.getEmbeddingRef()),
                        () -> schemaSupport.indexDimension(index),
                        () -> schemaSupport.registeredDimension(kbId));
        RedisVectorStore store = RedisVectorStore
                .builder(redisPool.sharedJedis(), model)
                .indexName(index)
                .prefix(kbKeyPrefix(kbId))
                // 可过滤 metadata（全部 TAG）：docId/kbId 两个库门字段。
                // 不声明这些字段则 RedisFilterExpressionConverter.doKey() 会抛
                // "Not allowed filter identifier name"，且索引层无字段可过滤（库门下推无从谈起）。
                .metadataFields(DocumentAclTags.METADATA_FIELDS)
                .initializeSchema(true)
                .build();
        // 立即按该模型维度建索引（beforeAnyWrite/Search 均可用；维度探测在 forRef 委托内部完成）
        store.afterPropertiesSet();
        // 新建索引已含库门字段；存量索引 afterPropertiesSet 会因已存在而跳过建schema，
        // 必须显式热补（FT.ALTER 不动向量数据，秒级完成）
        schemaSupport.ensureKbGateSchema(kbId);
        return store;
    }
}
