package com.wenqu.ai.service.knowledge;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.config.ConfigKeys;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.GraphEntityMapper;
import com.wenqu.ai.mapper.GraphExtractMapper;
import com.wenqu.ai.mapper.GraphTripleMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.mapper.KnowledgeMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.GraphEntity;
import com.wenqu.ai.model.GraphExtract;
import com.wenqu.ai.model.GraphTriple;
import com.wenqu.ai.model.Knowledge;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.model.User;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.model.ModelRegistryService;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;
import com.wenqu.ai.service.retrieval.RetrievalFilter;
import com.wenqu.ai.thread.ThreadPoolManager;
import com.wenqu.ai.vo.graph.GraphBuildVo;
import com.wenqu.ai.vo.graph.GraphChunkVo;
import com.wenqu.ai.vo.graph.GraphClearVo;
import com.wenqu.ai.vo.graph.GraphEntityDetailVo;
import com.wenqu.ai.vo.graph.GraphEntityTripleVo;
import com.wenqu.ai.vo.graph.GraphEntityVo;
import com.wenqu.ai.vo.graph.GraphNeighborVo;
import com.wenqu.ai.vo.graph.GraphRebuildTypesVo;
import com.wenqu.ai.vo.graph.GraphSearchHitVo;
import com.wenqu.ai.vo.graph.GraphStatusVo;
import com.wenqu.ai.vo.graph.GraphTripleRowVo;
import com.wenqu.ai.vo.graph.GraphTriplesVo;
import com.wenqu.ai.vo.graph.GraphViewEdgeVo;
import com.wenqu.ai.vo.graph.GraphViewNodeVo;
import com.wenqu.ai.vo.graph.GraphViewTotalsVo;
import com.wenqu.ai.vo.graph.GraphViewVo;
import lombok.extern.slf4j.Slf4j;

/**
 * GraphRAG（库级开关，默认关；MySQL 两表起步不上图数据库）：
 * <ul>
 *   <li><b>抽取</b>：文档块落库后每批固定 3 块合并调 LLM 抽「主体-关系-客体」，
 *       仅收原文陈述；哈希增量（extract 账本 contentHash 一致即跳过）、失败不重试（成本闸）、
 *       每块条数上限（maxTriplesPerChunk）；重建/删除按 doc/chunk 对账清理；</li>
 *   <li><b>检索扩展</b>：主检索命中后做<b>一跳</b>图扩展——命中块内容匹配实体 → 取三元组 →
 *       反查<b>真实知识块</b>以衰减分（触发命中块分 × 0.9）并入结果；不拼合成文本块
 *       （与 minContextScore 低分门兼容），数量封顶 expandTopK；</li>
 *   <li><b>构建</b>：手动按钮回溯存量（分页逐文档串行），进度内存可查；清图是显式动作。</li>
 * </ul>
 * <p>
 * 模型口径：抽取模型<b>归知识库</b>——知识库编辑里绑定（<code>graph_model_ref</code>，
 * 判权按库主：谁建库烧谁的模型，与向量/视觉模型同口径）；未绑定的回落<b>库主的个人默认聊天模型</b>
 * （<code>User.defaultModel</code>，按库主 uid 显式查询——它是配置引导的必配项②，配好即有）。
 * 两者皆空 = 不抽取并告警（fail-loud，不静默用别的模型烧 token）。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class GraphRagService {

    private final GraphEntityMapper entityMapper;
    private final GraphTripleMapper tripleMapper;
    private final GraphExtractMapper extractMapper;
    private final KnowledgeMapper knowledgeMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final AiDocumentMapper docMapper;
    private final ModelRegistryService modelRegistryService;
    private final ConfigService configService;
    /** 回落抽取模型读库主的个人默认聊天模型（异步抽取线程没有请求身份，按库主 uid 显式查询） */
    private final UserMapper userMapper;
    private final ChatClient chatClient;
    /** 检索扩展的权限判定（库级可见 + 文档级跟随库）：扩展块与主检索命中走同一套门，缺了就是越权入口 */
    private final ResourceVisibilityService visibility;

    public GraphRagService(GraphEntityMapper entityMapper, GraphTripleMapper tripleMapper,
                           GraphExtractMapper extractMapper, KnowledgeMapper knowledgeMapper,
                           KnowledgeBaseMapper kbMapper, AiDocumentMapper docMapper,
                           ModelRegistryService modelRegistryService, ConfigService configService,
                           UserMapper userMapper,
                           ChatClient chatClient, ResourceVisibilityService visibility) {
        this.entityMapper = entityMapper;
        this.tripleMapper = tripleMapper;
        this.extractMapper = extractMapper;
        this.knowledgeMapper = knowledgeMapper;
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.modelRegistryService = modelRegistryService;
        this.configService = configService;
        this.userMapper = userMapper;
        this.chatClient = chatClient;
        this.visibility = visibility;
    }

    /** 实体/谓词长度上限（超长即弃——LLM 偶发输出整段话当实体，直接挡在入库前） */
    static final int MAX_ENTITY_CHARS = 64;
    static final int MAX_PREDICATE_CHARS = 32;

    /** 构建进度（内存即可：重启丢进度重新点按钮即可，不值得为它建表） */
    private final Map<String, BuildProgress> buildProgress = new ConcurrentHashMap<>();

    /** 构建进度快照（status 端点用） */
    public static final class BuildProgress {
        public volatile boolean running;
        public volatile int total;
        public final AtomicInteger done = new AtomicInteger();
        public final AtomicInteger failed = new AtomicInteger();
        public volatile int extracted;
        public volatile String startedAt;
    }

    // ==================================================================================================
    // 归一（静态可测）
    // ==================================================================================================

    /** 实体归一：去所有空白 + 全角转半角 + 小写。中文实体同一写法的常见变体都收敛到这一个键 */
    public static String normalize(String name) {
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

    // ==================================================================================================
    // 抽取管线（解析完成钩子 / 手动构建共用）
    // ==================================================================================================

    /** 解析成功钩子（DocumentService 调用）：开关开启才投异步任务；uid/role 捕获自触发者（个人级模型判权用） */
    public void onDocParsed(String docId, String uid, String role) {
        try {
            AiDocument doc = docMapper.selectById(docId);
            if (doc == null || doc.getKbId() == null || doc.getKbId().isBlank()){ return; }
            KnowledgeBase kb = kbMapper.selectById(doc.getKbId());
            if (kb == null || !isGraphOn(kb)){ return; }
            ThreadPoolManager.execute(() -> {
                try {
                    extractDoc(docId, doc.getKbId(), uid, role);
                } catch (Exception e) {
                    log.warn("[GRAPH] 文档 {} 图谱抽取失败（不影响解析）: {}", docId, e.getMessage());
                }
            });
        } catch (Exception e) {
            log.warn("[GRAPH] 解析钩子异常（不影响解析）: docId={} {}", docId, e.getMessage());
        }
    }

    /** 手动构建（存量回溯）：整库逐文档串行抽取，进度内存可查；重复触发 fail-loud */
    public GraphBuildVo build(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null){ throw new BizException(404, "知识库不存在"); }
        if (!isGraphOn(kb)){ throw new BizException("请先开启该知识库的 GraphRAG 开关"); }
        BuildProgress progress = buildProgress.get(kbId);
        if (progress != null && progress.running) {
            throw new BizException("该库的图谱构建正在进行中（" + progress.done.get() + "/" + progress.total + "），请等它跑完");
        }
        List<AiDocument> docs = docMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                .eq(AiDocument::getKbId, kbId).eq(AiDocument::getStatus, 0));
        BuildProgress p = new BuildProgress();
        p.running = true;
        p.total = docs.size();
        p.startedAt = LocalDateTime.now().toString();
        buildProgress.put(kbId, p);
        // 身份兜底：抽取模型判权按库主（extractDoc 内解析）；库主缺失时才回落到触发者身份
        String uid = com.wenqu.ai.util.RequestUser.uid();
        String role = com.wenqu.ai.util.RequestUser.role();
        boolean submitted = ThreadPoolManager.execute(() -> {
            try {
                for (AiDocument d : docs) {
                    try {
                        p.extracted += extractDoc(d.getId(), kbId, uid, role);
                    } catch (Exception e) {
                        p.failed.incrementAndGet();
                        log.warn("[GRAPH] 构建：文档 {} 抽取失败: {}", d.getId(), e.getMessage());
                    } finally {
                        p.done.incrementAndGet();
                    }
                }
            } finally {
                p.running = false;
                log.info("[GRAPH] 构建（{}）完成：{}/{} 文档，三元组增量 {}，失败 {}",
                        kbId, p.done.get(), p.total, p.extracted, p.failed.get());
            }
        });
        if (!submitted) {
            // 提交被拒（队列满/池关闭）时 lambda 永不执行，finally 里的复位够不着——不摘掉就是
            // 该库永久显示「构建中」、再点构建永远被拒
            buildProgress.remove(kbId);
            throw new BizException("线程池繁忙，图谱构建未能启动，请稍后再试");
        }
        return new GraphBuildVo(true, docs.size());
    }

    /**
     * 补全实体类型（数据层迁移）：清空本库抽取账本后强制重建，让旧实体重新走带 st/ot 的抽取 prompt。
     * 只在用户显式触发时执行——会重新消耗抽取模型额度，不能混进普通构建的增量逻辑。
     */
    public GraphRebuildTypesVo rebuildTypes(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null){ throw new BizException(404, "知识库不存在"); }
        if (!isGraphOn(kb)){ throw new BizException("请先开启该知识库的 GraphRAG 开关"); }
        BuildProgress progress = buildProgress.get(kbId);
        if (progress != null && progress.running) {
            throw new BizException("该库的图谱构建正在进行中，请等它跑完");
        }
        String safeKb = kbId.replace("'", "''");
        int cleared = extractMapper.delete(new LambdaQueryWrapper<GraphExtract>()
                .inSql(GraphExtract::getDocId, "SELECT id FROM c_ai_document WHERE kb_id = '" + safeKb + "'"));
        GraphBuildVo started = build(kbId);
        log.info("[GRAPH] 补全实体类型：kb={} 清空抽取账本 {} 条，开始强制重建", kbId, cleared);
        return new GraphRebuildTypesVo(started.started(), started.total(), cleared);
    }

    public GraphStatusVo status(String kbId) {
        BuildProgress p = buildProgress.get(kbId);
        Long entities = entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>().eq(GraphEntity::getKbId, kbId));
        Long triples = tripleMapper.selectCount(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId));
        return new GraphStatusVo(
                p != null && p.running,
                p == null ? null : p.total,
                p == null ? null : p.done.get(),
                p == null ? null : p.failed.get(),
                p == null ? null : p.extracted,
                p == null ? null : p.startedAt,
                entities,
                triples);
    }

    /** 三元组浏览（带实体名与溯源文档名，分页；图视图一次拉大批——size 上限放宽到 500） */
    public GraphTriplesVo triples(String kbId, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(Math.max(10, size), 500);
        var pg = tripleMapper.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(p, s),
                new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId)
                        .orderByDesc(GraphTriple::getCreateTime));
        // 实体名与文档名批量映射
        Set<String> entityIds = new HashSet<>();
        Set<String> docIds = new HashSet<>();
        for (GraphTriple t : pg.getRecords()) {
            entityIds.add(t.getSubjectId());
            entityIds.add(t.getObjectId());
            if (t.getDocId() != null){ docIds.add(t.getDocId()); }
        }
        Map<String, String> names = new HashMap<>();
        if (!entityIds.isEmpty()) {
            entityMapper.selectBatchIds(entityIds).forEach(e -> names.put(e.getId(), e.getName()));
        }
        Map<String, String> docNames = new HashMap<>();
        if (!docIds.isEmpty()) {
            docMapper.selectBatchIds(docIds).forEach(d -> docNames.put(d.getId(), d.getFileName()));
        }
        List<GraphTripleRowVo> rows = new ArrayList<>();
        for (GraphTriple t : pg.getRecords()) {
            rows.add(new GraphTripleRowVo(
                    t.getId(),
                    names.getOrDefault(t.getSubjectId(), t.getSubjectId()),
                    t.getPredicate(),
                    names.getOrDefault(t.getObjectId(), t.getObjectId()),
                    docNames.getOrDefault(t.getDocId(), t.getDocId()),
                    t.getChunkId()));
        }
        return new GraphTriplesVo(rows, pg.getTotal(), p, s);
    }

    // ==================== §5 图谱可视化：聚合查询（只读，RBAC 沿 /graph/** 门控） ====================

    /**
     * 图谱视图（§5 核心接口）：按关联度取前 {@code limit} 个实体 + 这些实体之间的关系
     * （同一 (主体,谓词,客体) 的多条三元组合并成一条带计数的关系边）。
     * <p>
     * 与 {@link #triples} 的分工：triples 是逐条核对清单（带来源文档名），view 是<b>画图数据</b>——
     * 度数在库内 GROUP BY 聚合，前端不用再拉全量三元组自行统计（大库下 500 条采样会以偏概全）。
     * 零三元组的孤立实体不进视图（画出来只是孤点，徒增噪音）；实体数超 limit 时 truncated=true，
     * 前端提示「展示关联度最高的前 N 个」，完整定位交给 {@link #search}（超出视图的实体聚焦其邻域）。
     */
    public GraphViewVo view(String kbId, int limit) {
        requireKb(kbId);
        int n = Math.min(Math.max(20, limit), 500);
        // 度数 = 实体在三元组中出现的次数（主语/客体两侧各记一次）
        Map<String, Integer> degree = new HashMap<>();
        tripleMapper.subjectDegree(kbId)
            .forEach(r -> degree.merge(str(r.get("entityId")), ((Number) r.get("cnt")).intValue(), Integer::sum));
        tripleMapper.objectDegree(kbId)
            .forEach(r -> degree.merge(str(r.get("entityId")), ((Number) r.get("cnt")).intValue(), Integer::sum));
        // 前 N 实体（按度数降序；同名次保持稳定序，避免刷新后布局无谓抖动）
        List<String> topIds = degree.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(n)
                .map(Map.Entry::getKey)
                .toList();
        List<GraphViewNodeVo> nodes = new ArrayList<>();
        if (!topIds.isEmpty()) {
            Map<String, GraphEntity> ents = entityMapper.selectBatchIds(topIds).stream()
                    .collect(Collectors.toMap(GraphEntity::getId, e -> e));
            for (String id : topIds) {
                GraphEntity e = ents.get(id);
                if (e == null){ continue; }// 三元组残留但实体行已被清（清图非事务边界）：跳过// 三元组残留但实体行已被清（清图非事务边界）：跳过
                nodes.add(new GraphViewNodeVo(
                        e.getId(),
                        e.getName(),
                        degree.get(id),
                        e.getMentionCount(),
                        e.getType() == null || e.getType().isBlank() ? "其他" : e.getType()));
            }
        }
        List<GraphViewEdgeVo> edges = new ArrayList<>();
        if (!nodes.isEmpty()) {
            List<String> nodeIds = nodes.stream().map(GraphViewNodeVo::id).toList();
            for (Map<String, Object> r : tripleMapper.aggregateEdges(kbId, nodeIds)) {
                edges.add(new GraphViewEdgeVo(
                        str(r.get("sourceId")),
                        str(r.get("targetId")),
                        str(r.get("predicate")),
                        ((Number) r.get("cnt")).intValue()));
            }
        }
        GraphViewTotalsVo totals = new GraphViewTotalsVo(
                entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>().eq(GraphEntity::getKbId, kbId)),
                tripleMapper.selectCount(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId)));
        return new GraphViewVo(totals, n, degree.size() > nodes.size(), nodes, edges);
    }

    /**
     * 实体详情（§5 点实体看三元组）：实体的全部三元组（主/客两侧），带来源文档名与知识块定位
     * （chunkId/chunkIndex，前端「查看源块」用）。度数即三元组条数（与 view 的度数同口径）。
     */
    public GraphEntityDetailVo entityDetail(String kbId, String entityId) {
        requireKb(kbId);
        GraphEntity e = requireEntity(kbId, entityId);
        List<GraphTriple> ts = tripleMapper.selectList(new LambdaQueryWrapper<GraphTriple>()
                .eq(GraphTriple::getKbId, kbId)
                .and(w -> w.eq(GraphTriple::getSubjectId, entityId).or().eq(GraphTriple::getObjectId, entityId))
                .orderByDesc(GraphTriple::getCreateTime));
        Set<String> otherIds = new HashSet<>();
        Set<String> docIds = new HashSet<>();
        Set<String> chunkIds = new HashSet<>();
        for (GraphTriple t : ts) {
            otherIds.add(t.getSubjectId());
            otherIds.add(t.getObjectId());
            if (t.getDocId() != null){ docIds.add(t.getDocId()); }
            if (t.getChunkId() != null){ chunkIds.add(t.getChunkId()); }
        }
        Map<String, String> names = new HashMap<>();
        if (!otherIds.isEmpty()) {
            entityMapper.selectBatchIds(otherIds).forEach(x -> names.put(x.getId(), x.getName()));
        }
        Map<String, String> docNames = new HashMap<>();
        if (!docIds.isEmpty()) {
            docMapper.selectBatchIds(docIds).forEach(d -> docNames.put(d.getId(), d.getFileName()));
        }
        Map<String, Knowledge> chunks = chunkIds.isEmpty() ? Map.of()
                : knowledgeMapper.selectBatchIds(chunkIds).stream().collect(Collectors.toMap(Knowledge::getId, k -> k));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (GraphTriple t : ts) {
            Knowledge k = t.getChunkId() == null ? null : chunks.get(t.getChunkId());
            boolean isSubject = entityId.equals(t.getSubjectId());
            String otherId = isSubject ? t.getObjectId() : t.getSubjectId();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", t.getId());
            r.put("subjectId", t.getSubjectId());
            r.put("subject", names.getOrDefault(t.getSubjectId(), t.getSubjectId()));
            r.put("predicate", t.getPredicate());
            r.put("objectId", t.getObjectId());
            r.put("object", names.getOrDefault(t.getObjectId(), t.getObjectId()));
            // 关系对端：当前实体在主语位取宾语、反之取主语。聚合视图直接用它，前端不必再判方向。
            r.put("otherId", otherId);
            r.put("other", names.getOrDefault(otherId, otherId));
            r.put("doc", docNames.getOrDefault(t.getDocId(), t.getDocId()));
            r.put("docId", t.getDocId());
            r.put("chunkId", t.getChunkId());
            r.put("chunkIndex", k == null ? null : k.getChunkIndex());
            rows.add(r);
        }
        String entityType = e.getType() == null || e.getType().isBlank() ? "其他" : e.getType();
        // 两种聚合视图（右栏「按关系类型」「按来源文档」）：前端只做展示，分组口径由服务端定，
        // 免得两处各写一套「空谓词归其他」「空来源归未标注」的规则而慢慢漂移。
        return new GraphEntityDetailVo(
                new GraphEntityVo(e.getId(), e.getName(), entityType, parseAliases(e),
                        e.getMentionCount() == null ? 0 : e.getMentionCount()),
                ts.size(),
                rows.stream().map(r -> new GraphEntityTripleVo(
                        str(r.get("id")),
                        str(r.get("subjectId")),
                        str(r.get("subject")),
                        str(r.get("predicate")),
                        str(r.get("objectId")),
                        str(r.get("object")),
                        str(r.get("otherId")),
                        str(r.get("other")),
                        r.get("doc") == null ? null : String.valueOf(r.get("doc")),
                        r.get("docId") == null ? null : String.valueOf(r.get("docId")),
                        r.get("chunkId") == null ? null : String.valueOf(r.get("chunkId")),
                        r.get("chunkIndex") instanceof Number n ? n.intValue() : null)).toList(),
                GraphTripleGrouper.byPredicate(rows),
                GraphTripleGrouper.byDoc(rows));
    }

    /**
     * 实体邻域（§5 搜索定位的兜底）：搜索命中的实体不在默认视图前 N 里时，以它为中心取
     * 一跳邻域子图（该实体的全部三元组聚合），前端整体重渲染为聚焦视图——
     * 与 view() 的 nodes/edges 同构，渲染层零分叉。
     */
    public GraphNeighborVo neighbor(String kbId, String entityId) {
        GraphEntityDetailVo detail = entityDetail(kbId, entityId);
        List<GraphEntityTripleVo> ts = detail.triples();
        String centerId = entityId;
        Map<String, Integer> degree = new LinkedHashMap<>();
        // 聚合键 (subject,predicate,object) → 边；display 名映射已由 detail 做好（键用实体 id，显示时再换名）
        Map<String, Map<String, Object>> edgeByKey = new LinkedHashMap<>();
        for (GraphEntityTripleVo t : ts) {
            String s = t.subjectId();
            String o = t.objectId();
            degree.merge(s, 1, Integer::sum);
            degree.merge(o, 1, Integer::sum);
            String key = s + "|" + t.predicate() + "|" + o;
            edgeByKey.computeIfAbsent(key, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("source", s);
                m.put("target", o);
                m.put("predicate", t.predicate());
                m.put("count", 0);
                return m;
            }).merge("count", 1, (a, b) -> ((Number) a).intValue() + ((Number) b).intValue());
        }
        Map<String, String> names = new HashMap<>();
        names.put(centerId, detail.entity().name());
        for (GraphEntityTripleVo t : ts) {
            names.put(t.subjectId(), t.subject());
            names.put(t.objectId(), t.object());
        }
        Map<String, String> types = new HashMap<>();
        if (!degree.isEmpty()) {
            for (GraphEntity e : entityMapper.selectBatchIds(degree.keySet())) {
                types.put(e.getId(), e.getType() == null || e.getType().isBlank() ? "其他" : e.getType());
            }
        }
        List<GraphViewNodeVo> nodes = new ArrayList<>();
        for (Map.Entry<String, Integer> en : degree.entrySet()) {
            nodes.add(new GraphViewNodeVo(en.getKey(), names.getOrDefault(en.getKey(), en.getKey()),
                    en.getValue(), null, types.getOrDefault(en.getKey(), "其他")));
        }
        // 中心节点排最前（渲染层可据此给中心实体做视觉强调）
        nodes.sort((a, b) -> centerId.equals(a.id()) ? -1 : centerId.equals(b.id()) ? 1 : 0);
        List<GraphViewEdgeVo> edges = edgeByKey.values().stream()
                .map(m -> new GraphViewEdgeVo(str(m.get("source")), str(m.get("target")),
                        str(m.get("predicate")), ((Number) m.get("count")).intValue()))
                .toList();
        return new GraphNeighborVo(
                new GraphViewNodeVo(centerId, names.getOrDefault(centerId, centerId), null, null,
                        types.getOrDefault(centerId, "其他")),
                nodes,
                edges);
    }

    /**
     * 实体搜索（§5 按实体搜索定位）：按显示名/归一名模糊匹配（别名不参与——归一名已覆盖
     * 大小写/全半角差异，别名只影响抽取去重）。命中前 20 个，按提及次数降序。
     */
    public List<GraphSearchHitVo> search(String kbId, String q) {
        requireKb(kbId);
        String query = q == null ? "" : q.trim();
        if (query.isEmpty()){ return List.of(); }
        List<GraphEntity> hits = entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKbId, kbId)
                .and(w -> w.like(GraphEntity::getName, query).or().like(GraphEntity::getNameNorm, query))
                .orderByDesc(GraphEntity::getMentionCount)
                .last("LIMIT 20"));
        List<GraphSearchHitVo> out = new ArrayList<>();
        for (GraphEntity e : hits) {
            out.add(new GraphSearchHitVo(e.getId(), e.getName(),
                    e.getMentionCount() == null ? 0 : e.getMentionCount()));
        }
        return out;
    }

    /**
     * 知识块内容（§5 跳转源知识块）：按 chunkId 取块原文 + 所属文档，供实体三元组面板
     * 「查看源块」弹层展示——溯源闭环的最后一跳。跨库 chunkId 一律拒绝（不泄露他库内容）。
     */
    public GraphChunkVo chunk(String kbId, String chunkId) {
        requireKb(kbId);
        if (chunkId == null || chunkId.isBlank()){ throw new BizException(404, "知识块不存在"); }
        Knowledge k = knowledgeMapper.selectById(chunkId);
        if (k == null){ throw new BizException(404, "知识块不存在"); }
        AiDocument doc = k.getDocId() == null ? null : docMapper.selectById(k.getDocId());
        if (doc == null || !kbId.equals(doc.getKbId())){ throw new BizException(404, "知识块不存在"); }
        String content = k.getContent() == null ? "" : k.getContent();
        int max = Math.max(500, configService.getInt(ConfigKeys.GRAPHRAG_CHUNK_VIEW_MAX_CHARS, 4000));
        boolean truncated = content.length() > max;
        return new GraphChunkVo(
                k.getId(),
                doc.getId(),
                doc.getFileName(),
                k.getChunkIndex(),
                k.getTitle(),
                k.getTitlePath(),
                truncated ? content.substring(0, max) : content,
                truncated);
    }

    private void requireKb(String kbId) {
        if (kbMapper.selectById(kbId) == null){ throw new BizException(404, "知识库不存在"); }
    }

    private GraphEntity requireEntity(String kbId, String entityId) {
        GraphEntity e = entityId == null ? null : entityMapper.selectById(entityId);
        if (e == null || !kbId.equals(e.getKbId())){ throw new BizException(404, "实体不存在"); }
        return e;
    }

    /** 实体别名 JSON → 列表（解析失败/为空返回空列表；展示封顶 8 条，与写入上限一致） */
    private List<String> parseAliases(GraphEntity e) {
        try {
            if (e.getAliases() == null || e.getAliases().isBlank()){ return List.of(); }
            List<String> list = JSON.parseArray(e.getAliases(), String.class);
            return list == null ? List.of() : list.stream().limit(8).toList();
        } catch (Exception ignored) {
            return List.of();
        }
    }

    /** 清空该库图谱（显式动作；开关关闭不删数据）；三元组/实体/抽取记录同事务，不留悬空边 */
    @Transactional(rollbackFor = Exception.class)
    public GraphClearVo clear(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null){ throw new BizException(404, "知识库不存在"); }
        BuildProgress p = buildProgress.get(kbId);
        if (p != null && p.running){ throw new BizException("构建进行中，请等它跑完或稍后再清"); }
        int t = tripleMapper.delete(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId));
        int e = entityMapper.delete(new LambdaQueryWrapper<GraphEntity>().eq(GraphEntity::getKbId, kbId));
        int x = extractMapper.delete(new LambdaQueryWrapper<GraphExtract>()
                .inSql(GraphExtract::getDocId, "SELECT id FROM c_ai_document WHERE kb_id = '"
                        + kbId.replace("'", "''") + "'"));
        log.info("[GRAPH] 清空图谱（{}）：三元组 {} / 实体 {} / 抽取记录 {}", kbId, t, e, x);
        return new GraphClearVo(t, e);
    }

    /**
     * 单文档抽取（对账式）：块在账本且哈希一致 → 跳过；块消失 → 连带清三元组；新/变更块 → 批抽。
     *
     * @return 本次新抽出的三元组条数
     */
    int extractDoc(String docId, String kbId, String uid, String role) {
        // 抽取模型：库级绑定优先（知识库编辑里选择，归库主），空则回落**库主的个人默认聊天模型**
        // User.defaultModel（配置引导必配项②：异步抽取线程没有请求身份，按库主 uid 显式查询）。
        // 判权主体一律按**库主**：抽取跑在异步线程、没有请求身份，谁建库烧谁的模型。
        KnowledgeBase kb = kbMapper.selectById(kbId);
        String kbRef = kb == null || kb.getGraphModelRef() == null ? "" : kb.getGraphModelRef().trim();
        String principalUid = kb != null && kb.getCreatedBy() != null && !kb.getCreatedBy().isBlank()
                ? kb.getCreatedBy() : uid;
        String modelRef = kbRef;
        String modelSource = "库级绑定";
        if (modelRef.isEmpty()) {
            User owner = userMapper.selectById(principalUid);
            modelRef = owner == null || owner.getDefaultModel() == null ? "" : owner.getDefaultModel().trim();
            modelSource = "库主默认聊天模型";
        }
        if (modelRef.isEmpty()) {
            throw new BizException("未配置 GraphRAG 抽取模型：请在知识库编辑里选择抽取模型"
                    + "（或由库主在个人设置里设置默认聊天模型），抽取跳过");
        }
        log.info("[GRAPH] 抽取模型 kb={} model={} 来源={}", kbId, modelRef, modelSource);
        modelRegistryService.assertUsable(modelRef, principalUid, role);
        List<Knowledge> chunks = knowledgeMapper.selectList(new LambdaQueryWrapper<Knowledge>()
                .eq(Knowledge::getDocId, docId).orderByAsc(Knowledge::getChunkIndex));
        Map<String, GraphExtract> account = new HashMap<>();
        extractMapper.selectList(new LambdaQueryWrapper<GraphExtract>().eq(GraphExtract::getDocId, docId))
                .forEach(r -> account.put(r.getChunkId(), r));
        Set<String> aliveChunkIds = chunks.stream().map(Knowledge::getId).collect(Collectors.toSet());
        // 对账清理：块已消失（被重建删掉）→ 连带清抽取记录与三元组
        for (GraphExtract r : account.values()) {
            if (!aliveChunkIds.contains(r.getChunkId())) {
                extractMapper.deleteById(r.getId());
                tripleMapper.delete(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getChunkId, r.getChunkId()));
            }
        }
        int maxPerChunk = Math.max(1, ConfigDefaults.GRAPHRAG_MAX_TRIPLES_PER_CHUNK);
        int batchChunks = Math.max(1, ConfigDefaults.GRAPHRAG_BATCH_CHUNKS);
        int extracted = 0;
        List<Knowledge> batch = new ArrayList<>();
        for (Knowledge chunk : chunks) {
            GraphExtract prev = account.get(chunk.getId());
            if (prev != null && chunk.getContentHash() != null && chunk.getContentHash()
                .equals(prev.getContentHash())) {
                continue;   // 哈希一致：已抽过，跳过（增量核心）
            }
            batch.add(chunk);
            if (batch.size() >= batchChunks) {
                extracted += extractBatch(kbId, batch, modelRef, maxPerChunk);
                batch = new ArrayList<>();
            }
        }
        if (!batch.isEmpty()) {
            extracted += extractBatch(kbId, batch, modelRef, maxPerChunk);
        }
        return extracted;
    }

    /** 一批（若干块）合并抽取：单块失败整批记 failed（不重试），账本照记（哈希相同不再白烧） */
    private int extractBatch(String kbId, List<Knowledge> batch, String modelRef, int maxPerChunk) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("从下面的知识库片段中抽取「主体-关系-客体」三元组。规则：\n")
                .append("1. 只抽取原文明确陈述的事实关系，禁止推断、补全或使用外部知识；\n")
                .append("2. 每个片段最多 ").append(maxPerChunk).append(" 条；没有可抽取的关系就输出空数组；\n")
                .append("3. 主体/客体是简短实体名（公司/人名/地名/产品/条款编号等），关系是一个短语（如 母公司、位于、成立于、适用范围）；\n")
                .append("4. 同时给出主体/客体类型 st/ot，只能从「人物/机构/法规/概念/产品/地点/时间/其他」中选，无法判断用「其他」；\n")
                .append("5. 严格输出 JSON 数组，不要输出任何其它文字：")
                .append("[{\"chunk\":片段序号,\"s\":\"主体\",\"st\":\"机构\",\"p\":\"关系\",\"o\":\"客体\",\"ot\":\"概念\"}]\n\n");
        for (int i = 0; i < batch.size(); i++) {
            Knowledge c = batch.get(i);
            String content = c.getContent() == null ? "" : c.getContent();
            if (content.length() > 1200){ content = content.substring(0, 1200); }
            prompt.append("【片段 ").append(i + 1).append("】标题：").append(c.getTitle() == null ? "" : c.getTitle())
                    .append("\n").append(content).append("\n\n");
        }
        int triples = 0;
        boolean ok = true;
        String answer = null;
        try {
            var resp = chatClient.prompt()
                    .user(prompt.toString())
                    .options(OpenAiChatOptions.builder()
                            .model(modelRef)
                            .internalToolExecutionEnabled(false)
                            .build())
                    .call()
                    .chatResponse();
            answer = resp == null || resp.getResult() == null || resp.getResult().getOutput() == null
                    ? "" : resp.getResult().getOutput().getText();
        } catch (Exception e) {
            ok = false;
            log.warn("[GRAPH] 批抽取 LLM 调用失败（kb={}）: {}", kbId, e.getMessage());
        }
        if (ok) {
            List<RawTriple> raw = parseTriples(answer, batch.size(), maxPerChunk);
            for (RawTriple t : raw) {
                if (t.chunkIndex < 1 || t.chunkIndex > batch.size()){ continue; }
                Knowledge src = batch.get(t.chunkIndex - 1);
                if (saveTriple(kbId, src, t)){ triples++; }
            }
        }
        // 账本：每块一行（uk_chunk；变更块先删后写）
        for (Knowledge c : batch) {
            GraphExtract prev = extractMapper.selectOne(new LambdaQueryWrapper<GraphExtract>()
                    .eq(GraphExtract::getChunkId, c.getId()).last("LIMIT 1"));
            if (prev != null){ extractMapper.deleteById(prev.getId()); }
            GraphExtract rec = new GraphExtract();
            rec.setId(UUID.randomUUID().toString());
            rec.setDocId(c.getDocId());
            rec.setChunkId(c.getId());
            rec.setContentHash(c.getContentHash() == null ? "" : c.getContentHash());
            rec.setStatus(ok ? "done" : "failed");
            rec.setTripleCount(ok ? triples : 0);
            rec.setCreatedAt(LocalDateTime.now());
            try {
                extractMapper.insert(rec);
            } catch (DuplicateKeyException ignored) {
            }
        }
        return ok ? triples : 0;
    }

    /** 抽取结果 record（静态可测：JSON 解析与每块配额在此收口） */
    public record RawTriple(int chunkIndex, String subject, String subjectType,
                            String predicate, String object, String objectType) {}

    /** 实体类型白名单：与抽取 prompt、前端图例同口径 */
    private static final java.util.Set<String> ENTITY_TYPES = java.util.Set.of(
            "人物", "机构", "法规", "概念", "产品", "地点", "时间", "其他");

    /** 模型可能给近义类型（组织/公司/法律/系统…）：收敛到 8 个标准类，判断不了归「其他」 */
    static String canonicalType(String raw) {
        String t = str(raw);
        if (t.isEmpty()){ return "其他"; }
        if (ENTITY_TYPES.contains(t)){ return t; }
        if (t.contains("人") || t.contains("角色")){ return "人物"; }
        if (t.contains("机构") || t.contains("组织") || t.contains("公司") || t.contains("单位")
                || t.contains("部门") || t.contains("团体")) { return "机构"; }
        if (t.contains("法") || t.contains("条例") || t.contains("条款") || t.contains("制度")){ return "法规"; }
        if (t.contains("产品") || t.contains("系统") || t.contains("软件") || t.contains("功能")
                || t.contains("组件") || t.contains("模块")) { return "产品"; }
        if (t.contains("地点") || t.contains("地区") || t.contains("城市") || t.contains("国家")
                || t.contains("地址")) { return "地点"; }
        if (t.contains("时间") || t.contains("日期") || t.contains("年份")){ return "时间"; }
        if (t.contains("概念") || t.contains("术语") || t.contains("指标") || t.contains("属性")){ return "概念"; }
        return "其他";
    }

    /**
     * 解析 LLM 输出为三元组：容忍 markdown 代码围栏；每块超出 maxPerChunk 的条目丢弃；
     * 主体/客体/谓词超长或为空的丢弃。解析失败返回空列表（调用方整批记 failed）。
     */
    public static List<RawTriple> parseTriples(String answer, int batchCount, int maxPerChunk) {
        List<RawTriple> out = new ArrayList<>();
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
                if (m == null){ continue; }
                int chunkIndex = m.get("chunk") instanceof Number n ? n.intValue() : 1;
                String s = str(m.get("s"));
                String p = str(m.get("p"));
                String o = str(m.get("o"));
                if (s.isEmpty() || p.isEmpty() || o.isEmpty()){ continue; }
                if (s.length() > MAX_ENTITY_CHARS
                    || o.length() > MAX_ENTITY_CHARS || p.length() > MAX_PREDICATE_CHARS){ continue; }
                int used = perChunk.merge(chunkIndex, 1, Integer::sum);
                if (used > maxPerChunk){ continue; }// 每块配额：超出的直接丢（成本闸）// 每块配额：超出的直接丢（成本闸）
                out.add(new RawTriple(chunkIndex, s, canonicalType(str(m.get("st"))),
                        p, o, canonicalType(str(m.get("ot")))));
            }
        } catch (Exception e) {
            return List.of();   // JSON 解析失败：整批按失败记账
        }
        return out;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    /** 实体 upsert + 三元组入库（唯一键幂等），返回是否新增成功 */
    private boolean saveTriple(String kbId, Knowledge chunk, RawTriple t) {
        try {
            GraphEntity subject = upsertEntity(kbId, t.subject(), t.subjectType());
            GraphEntity object = upsertEntity(kbId, t.object(), t.objectType());
            GraphTriple triple = new GraphTriple();
            triple.setId(UUID.randomUUID().toString());
            triple.setKbId(kbId);
            triple.setSubjectId(subject.getId());
            triple.setPredicate(t.predicate());
            triple.setObjectId(object.getId());
            triple.setChunkId(chunk.getId());
            triple.setDocId(chunk.getDocId());
            triple.setCreateTime(LocalDateTime.now());
            tripleMapper.insert(triple);
            return true;
        } catch (DuplicateKeyException e) {
            return false;   // 同库同主谓客已存在（幂等）
        } catch (Exception e) {
            log.warn("[GRAPH] 三元组入库失败: {}", e.getMessage());
            return false;
        }
    }

    /** 实体 upsert：归一命中复用（mention+1，新写法进 aliases），否则新建；类型可补全但不被泛化覆盖 */
    private GraphEntity upsertEntity(String kbId, String rawName, String rawType) {
        String norm = normalize(rawName);
        if (norm.isEmpty()){ throw new BizException("实体归一后为空"); }
        String type = canonicalType(rawType);
        GraphEntity existing = entityMapper.selectOne(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKbId, kbId).eq(GraphEntity::getNameNorm, norm).last("LIMIT 1"));
        if (existing != null) {
            existing.setMentionCount((existing.getMentionCount() == null ? 0 : existing.getMentionCount()) + 1);
            if (!existing.getName().equals(rawName)){ appendAlias(existing, rawName); }
            // 存量实体可能没有类型：后续抽取给出明确类型时补上；已有明确类型不被「其他」覆盖
            String oldType = existing.getType();
            if ((oldType == null || oldType.isBlank() || "其他".equals(oldType)) && !"其他".equals(type)) {
                existing.setType(type);
            }
            entityMapper.updateById(existing);
            return existing;
        }
        GraphEntity e = new GraphEntity();
        e.setId(UUID.randomUUID().toString());
        e.setKbId(kbId);
        e.setName(rawName.length() > 128 ? rawName.substring(0, 128) : rawName);
        e.setNameNorm(norm.length() > 128 ? norm.substring(0, 128) : norm);
        e.setType(type);
        e.setMentionCount(1);
        e.setCreateTime(LocalDateTime.now());
        try {
            entityMapper.insert(e);
            return e;
        } catch (DuplicateKeyException ex) {
            // 并发下另一线程先建了：回查
            return entityMapper.selectOne(new LambdaQueryWrapper<GraphEntity>()
                    .eq(GraphEntity::getKbId, kbId).eq(GraphEntity::getNameNorm, norm).last("LIMIT 1"));
        }
    }

    private void appendAlias(GraphEntity e, String alias) {
        try {
            List<String> aliases = e.getAliases() == null || e.getAliases().isBlank()
                    ? new ArrayList<>() : new ArrayList<>(JSON.parseArray(e.getAliases(), String.class));
            String trimmed = alias.length() > 64 ? alias.substring(0, 64) : alias;
            if (!aliases.contains(trimmed)) {
                if (aliases.size() >= 8){ aliases.remove(0); }// 别名数量上限，防无限膨胀// 别名数量上限，防无限膨胀
                aliases.add(trimmed);
                String json = JSON.toJSONString(aliases);
                e.setAliases(json.length() > 1000 ? json.substring(0, 1000) : json);
            }
        } catch (Exception ignored) {
        }
    }

    /** 文档删除钩子：该文档的三元组与抽取记录随删（实体保留——无三元组引用的实体不参与图扩展，无害） */
    public void onDocDeleted(String docId) {
        int t = tripleMapper.delete(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getDocId, docId));
        int x = extractMapper.delete(new LambdaQueryWrapper<GraphExtract>().eq(GraphExtract::getDocId, docId));
        if (t + x > 0){ log.info("[GRAPH] 文档 {} 图谱数据已清理：三元组 {} / 抽取记录 {}", docId, t, x); }
    }

    // ==================================================================================================

    // ==================================================================================================
    // 检索图扩展（一跳）
    // ==================================================================================================

    /**
     * 主检索收口处的图扩展：命中块内容匹配实体 → 一跳三元组 → 反查真实知识块并入（衰减分 ×0.9）。
     * 开关按 kbIds 里 graph_enabled=1 的库生效；没开或无命中原样返回。
     */
    public List<HybridRetrievalService.Hit> expand(List<HybridRetrievalService.Hit> hits,
                                                   Collection<String> kbIds,
                                                   HybridRetrievalService.RetrievalDiag diag) {
        return expand(hits, kbIds, diag, RetrievalFilter.NONE);
    }

    /**
     * 主检索收口处的图扩展：命中块内容匹配实体 → 一跳三元组 → 反查真实知识块并入（衰减分 ×0.9）。
     * <p>扩展块与主检索命中同一份 {@link RetrievalFilter}：主路被标签/类型/时间筛掉的文档，
     * 不能从图路又塞回上下文与引用面板。
     */
    public List<HybridRetrievalService.Hit> expand(List<HybridRetrievalService.Hit> hits,
                                                   Collection<String> kbIds,
                                                   HybridRetrievalService.RetrievalDiag diag,
                                                   RetrievalFilter filter) {
        RetrievalFilter f = filter == null ? RetrievalFilter.NONE : filter;
        if (hits == null || hits.isEmpty()){ return hits; }
        // 开启了 GraphRAG 的库（与本次检索范围求交）
        List<KnowledgeBase> graphKbs = kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getGraphEnabled, 1));
        if (graphKbs.isEmpty()){ return hits; }
        Set<String> scope = graphKbs.stream().map(KnowledgeBase::getId).collect(Collectors.toSet());
        if (kbIds != null && !kbIds.isEmpty()) {
            scope.retainAll(kbIds);
        }
        // 库级权限收口：graph_enabled 只说明「哪些库开了图谱」，不说明这一轮的用户看得见它们。
        // 不与可见库求交的话，kbIds 为空（非围墙轮）时 scope 就是全平台开了图谱的库——别人的
        // 私有库会经三元组扩进本轮上下文。判定与主检索同一来源（ResourceVisibilityService）；
        // 查不了就放弃本轮扩展（fail-closed，宁少扩不越权），无请求身份的线程按 SYSTEM 判定同口径。
        Set<String> visibleKbIds = visibleKbIdsOf();
        if (visibleKbIds == null){ return hits; }
        scope.retainAll(visibleKbIds);
        if (scope.isEmpty()){ return hits; }
        // 库级图扩展上限（全局槽位已退役 2026-11-14）：多库轮取参与库最大值，与召回量两键同口径；
        // 未配/非法值回落内置默认，显式 0=不扩展
        int expandTopK = graphKbs.stream().filter(kb -> scope.contains(kb.getId()))
                .mapToInt(kb -> {
                    String v = KbParamCodec.parse(kb.getQueryParams()).get(KbParamCodec.GRAPH_EXPAND_TOP_K);
                    if (v == null){ return ConfigDefaults.GRAPH_EXPAND_TOP_K; }
                    try {
                        return Math.max(0, Integer.parseInt(v));
                    } catch (NumberFormatException e) {
                        return ConfigDefaults.GRAPH_EXPAND_TOP_K;
                    }
                })
                .max()
                .orElse(ConfigDefaults.GRAPH_EXPAND_TOP_K);
        if (expandTopK == 0){ return hits; }

        Set<String> existingKIds = hits.stream().map(HybridRetrievalService.Hit::knowledgeId)
                .filter(BlankCheck::nonBlank).collect(Collectors.toSet());
        // 命中块内容匹配实体（取分数最高的前 8 个命中块做触发源）
        Map<String, Double> triggerEntityScore = new HashMap<>();
        for (HybridRetrievalService.Hit hit : hits.stream()
                .sorted(Comparator.comparingDouble(HybridRetrievalService.Hit::score).reversed())
                .limit(8).toList()) {
            String content = hit.content() == null ? "" : hit.content();
            String title = hit.title() == null ? "" : hit.title();
            double score = hit.rerankScore() != null ? hit.rerankScore() : hit.score();
            List<GraphEntity> candidates = entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                    .in(GraphEntity::getKbId, scope)
                    .orderByDesc(GraphEntity::getMentionCount)
                    .last("LIMIT 300"));
            int matched = 0;
            for (GraphEntity e : candidates) {
                if (matched >= 3){ break; }// 每个命中块最多触发 3 个实体（防长文本海量匹配）// 每个命中块最多触发 3 个实体（防长文本海量匹配）
                if (e.getName() == null || e.getName().length() < 2){ continue; }
                if ((content.contains(e.getName()) || title.contains(e.getName()))
                        && score > triggerEntityScore.getOrDefault(e.getId(), 0.0)) {
                    triggerEntityScore.put(e.getId(), score);
                    matched++;
                }
            }
        }
        if (triggerEntityScore.isEmpty()){ return hits; }
        // 一跳三元组
        List<GraphTriple> triples = tripleMapper.selectList(new LambdaQueryWrapper<GraphTriple>()
                .in(GraphTriple::getKbId, scope)
                .and(qw -> qw.in(GraphTriple::getSubjectId, triggerEntityScore.keySet())
                        .or().in(GraphTriple::getObjectId, triggerEntityScore.keySet()))
                .last("LIMIT 100"));
        if (triples.isEmpty()){ return hits; }
        // 三元组 → 源块（真实块），按「两端实体触发分最高值 × 0.9」衰减，去重、封顶
        List<GraphTriple> picked = triples.stream()
                .sorted((a, b) -> Double.compare(
                        Math.max(triggerEntityScore.getOrDefault(b.getSubjectId(),
                            0.0),
                                triggerEntityScore.getOrDefault(b.getObjectId(), 0.0)),
                        Math.max(triggerEntityScore.getOrDefault(a.getSubjectId(), 0.0),
                                triggerEntityScore.getOrDefault(a.getObjectId(), 0.0))))
                .limit(expandTopK * 2L)
                .toList();
        Map<String, HybridRetrievalService.Hit> added = new LinkedHashMap<>();
        // 文档级权限与生效态先批量判（与主检索的晚绑定过滤同源同口径），再进并入循环——
        // 扩展块最后进的是同一份上下文与引用面板，主检索那道「库可读 且 文档自身可读（未配置共享跟随库）」
        // 这里一道都不能少；查询失败按空集 fail-closed，无权/弃用文档的块绝不因一次 DB 抖动混进来。
        List<String> candidateChunkIds = picked.stream()
                .map(GraphTriple::getChunkId)
                .filter(id -> id != null && !existingKIds.contains(id))
                .distinct()
                .toList();
        Map<String, Knowledge> chunkById = candidateChunkIds.isEmpty()
                ? Map.of()
                : knowledgeMapper.selectBatchIds(candidateChunkIds).stream()
                        .collect(Collectors.toMap(Knowledge::getId, k -> k, (a, b) -> a));
        Map<String, String> allowedDocKb = allowedDocKbOf(chunkById.values(), f);
        for (GraphTriple t : picked) {
            if (added.size() >= expandTopK){ break; }
            if (t.getChunkId() == null
                || existingKIds.contains(t.getChunkId()) || added.containsKey(t.getChunkId())){ continue; }
            Knowledge chunk = chunkById.get(t.getChunkId());
            if (chunk == null || (chunk.getStatus() != null && chunk.getStatus() == 1)){ continue; }
            if (t.getKbId() != null && !scope.contains(t.getKbId())){ continue; }
            String docId = chunk.getDocId() == null ? "" : String.valueOf(chunk.getDocId()).trim();
            if (!docId.isEmpty() && !allowedDocKb.containsKey(docId)){ continue; }
            double origin = Math.max(triggerEntityScore.getOrDefault(t.getSubjectId(), 0.0),
                    triggerEntityScore.getOrDefault(t.getObjectId(), 0.0));
            if (origin <= 0){ continue; }
            double score = origin * 0.9;
            List<String> images = List.of();
            try {
                if (chunk.getImages() != null && !chunk.getImages()
                    .isBlank()){ images = JSON.parseArray(chunk.getImages(), String.class); }
            } catch (Exception ignored) {
            }
            // 归属库回填：分域门/重排收敛/引用展示都按命中块 kbId 取参数，缺失会被当成“无库归属”回落内置默认。
            // 以文档当前所属库为准（文档移动后图谱数据随迁，但文档行才是归属真源）；取不到再退三元组所属库。
            String chunkKbId = docId.isEmpty() ? null : allowedDocKb.get(docId);
            if (chunkKbId == null || chunkKbId.isBlank()){ chunkKbId = t.getKbId(); }
            added.put(chunk.getId(), new HybridRetrievalService.Hit(
                    chunk.getId(), chunk.getDocId(), chunk.getTitle(), chunk.getContent(), images,
                    score, chunk.getChunkIndex(), chunk.getTitlePath(), null, chunkKbId));
        }
        if (added.isEmpty()){ return hits; }
        if (diag != null){ diag.addGraphExpanded(added.size()); }
        List<HybridRetrievalService.Hit> out = new ArrayList<>(hits);
        out.addAll(added.values());
        out.sort((a, b) -> Double.compare(b.score(), a.score()));
        log.debug("[GRAPH] 图扩展并入 {} 块（命中触发实体 {} 个）", added.size(), triggerEntityScore.size());
        return out;
    }

    /**
     * 当前身份可见的知识库集合（判定与 {@code HybridRetrievalService#loadVisibleKbIds} 同一来源）。
     *
     * @return null = 判不了（查询失败）——调用方据此放弃本轮扩展；扩展是锦上添花，
     *         判不了就一朵不锦，绝不拿「全当可见」赌
     */
    private Set<String> visibleKbIdsOf() {
        try {
            ResourceVisibilityService.Principal p = new ResourceVisibilityService.Principal(
                    com.wenqu.ai.util.RequestUser.uid(), com.wenqu.ai.util.RequestUser.departmentId(),
                    com.wenqu.ai.util.RequestUser.role());
            Set<String> visible = new HashSet<>();
            for (KnowledgeBase kb : kbMapper.selectList(null)) {
                // 消费侧库门：官方内置库（手册）登录即可读；其余谁建归谁
                if (visibility.canReadBuiltinKb(p, kb.getBuiltin(), kb.getCreatedBy())) {
                    visible.add(kb.getId());
                }
            }
            return visible;
        } catch (Exception e) {
            log.error("[FAIL-LOUD] 图扩展查询可见知识库失败，本轮扩展放弃: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 扩展候选块涉及的文档里，本轮用户可见且生效中的 docId → 所属库 kbId 映射。
     * 生效判据与主检索 {@code loadNonRetrievableDocIds} 同口径（status=0 且未删——弃用 1/解析中 2/
     * 解析失败 3 的块不复活）；可见判据与主检索晚绑定过滤同源（文档恒跟随所属库，库门即判定）。
     * 手动知识块（docId 空）不在文档管辖内，调用方按主检索同一口径直接放行。
     * <p>带回 kbId 是为了让扩展块与主检索命中同一口径取库级参数（分域门/重排收敛/引用归属）。
     */
    private Map<String, String> allowedDocKbOf(Collection<Knowledge> chunks, RetrievalFilter filter) {
        RetrievalFilter f = filter == null ? RetrievalFilter.NONE : filter;
        Set<String> docIds = chunks.stream()
                .map(Knowledge::getDocId)
                .filter(id -> id != null && !String.valueOf(id).isBlank())
                .map(String::valueOf)
                .collect(Collectors.toSet());
        if (docIds.isEmpty()){ return Map.of(); }
        try {
            ResourceVisibilityService.Principal p = new ResourceVisibilityService.Principal(
                    com.wenqu.ai.util.RequestUser.uid(), com.wenqu.ai.util.RequestUser.departmentId(),
                    com.wenqu.ai.util.RequestUser.role());
            Map<String, String> allowed = new HashMap<>();
            for (AiDocument d : docMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                    .in(AiDocument::getId, docIds))) {
                if (d.getStatus() == null || d.getStatus() != 0){ continue; }
                if (d.getDeleted() != null && d.getDeleted() != 0){ continue; }
                if (!f.accepts(d, d.getKbId())){ continue; }
                allowed.put(String.valueOf(d.getId()), d.getKbId());
            }
            return allowed;
        } catch (Exception e) {
            log.error("[FAIL-LOUD] 图扩展文档权限判定失败，候选块全部放弃（fail-closed）: {}", e.getMessage());
            return Map.of();
        }
    }

    /** blank 判断小工具（避免为了两个方法引入 Commons Lang） */
    static final class BlankCheck {
        static boolean nonBlank(String s) { return s != null && !s.isBlank(); }
    }

    private boolean isGraphOn(KnowledgeBase kb) {
        return kb.getGraphEnabled() != null && kb.getGraphEnabled() == 1;
    }
}
