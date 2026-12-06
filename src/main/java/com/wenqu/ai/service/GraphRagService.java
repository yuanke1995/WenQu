package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
import com.wenqu.ai.thread.ThreadPoolManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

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
        if (name == null) return "";
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toCharArray()) {
            if (Character.isWhitespace(c)) continue;
            if (c >= 'Ａ' && c <= 'Ｚ') c = (char) (c - 'Ａ' + 'A');         // 全角大写 → 半角
            else if (c >= 'ａ' && c <= 'ｚ') c = (char) (c - 'ａ' + 'a');     // 全角小写 → 半角
            else if (c >= '０' && c <= '９') c = (char) (c - '０' + '0');     // 全角数字 → 半角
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
            if (doc == null || doc.getKbId() == null || doc.getKbId().isBlank()) return;
            KnowledgeBase kb = kbMapper.selectById(doc.getKbId());
            if (kb == null || !isGraphOn(kb)) return;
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
    public Map<String, Object> build(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null) throw new BizException(404, "知识库不存在");
        if (!isGraphOn(kb)) throw new BizException("请先开启该知识库的 GraphRAG 开关");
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
        return Map.of("started", true, "total", docs.size());
    }

    /**
     * 补全实体类型（数据层迁移）：清空本库抽取账本后强制重建，让旧实体重新走带 st/ot 的抽取 prompt。
     * 只在用户显式触发时执行——会重新消耗抽取模型额度，不能混进普通构建的增量逻辑。
     */
    public Map<String, Object> rebuildTypes(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null) throw new BizException(404, "知识库不存在");
        if (!isGraphOn(kb)) throw new BizException("请先开启该知识库的 GraphRAG 开关");
        BuildProgress progress = buildProgress.get(kbId);
        if (progress != null && progress.running) {
            throw new BizException("该库的图谱构建正在进行中，请等它跑完");
        }
        String safeKb = kbId.replace("'", "''");
        int cleared = extractMapper.delete(new LambdaQueryWrapper<GraphExtract>()
                .inSql(GraphExtract::getDocId, "SELECT id FROM c_ai_document WHERE kb_id = '" + safeKb + "'"));
        Map<String, Object> out = new LinkedHashMap<>(build(kbId));
        out.put("clearedLedger", cleared);
        log.info("[GRAPH] 补全实体类型：kb={} 清空抽取账本 {} 条，开始强制重建", kbId, cleared);
        return out;
    }

    public Map<String, Object> status(String kbId) {
        BuildProgress p = buildProgress.get(kbId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("building", p != null && p.running);
        if (p != null) {
            out.put("total", p.total);
            out.put("done", p.done.get());
            out.put("failed", p.failed.get());
            out.put("extracted", p.extracted);
            out.put("startedAt", p.startedAt);
        }
        Long entities = entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>().eq(GraphEntity::getKbId, kbId));
        Long triples = tripleMapper.selectCount(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId));
        out.put("entities", entities);
        out.put("triples", triples);
        return out;
    }

    /** 三元组浏览（带实体名与溯源文档名，分页；图视图一次拉大批——size 上限放宽到 500） */
    public Map<String, Object> triples(String kbId, int page, int size) {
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
            if (t.getDocId() != null) docIds.add(t.getDocId());
        }
        Map<String, String> names = new HashMap<>();
        if (!entityIds.isEmpty()) {
            entityMapper.selectBatchIds(entityIds).forEach(e -> names.put(e.getId(), e.getName()));
        }
        Map<String, String> docNames = new HashMap<>();
        if (!docIds.isEmpty()) {
            docMapper.selectBatchIds(docIds).forEach(d -> docNames.put(d.getId(), d.getFileName()));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (GraphTriple t : pg.getRecords()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", t.getId());
            r.put("subject", names.getOrDefault(t.getSubjectId(), t.getSubjectId()));
            r.put("predicate", t.getPredicate());
            r.put("object", names.getOrDefault(t.getObjectId(), t.getObjectId()));
            r.put("doc", docNames.getOrDefault(t.getDocId(), t.getDocId()));
            r.put("chunkId", t.getChunkId());
            rows.add(r);
        }
        return Map.of("rows", rows, "total", pg.getTotal(), "page", p, "size", s);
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
    public Map<String, Object> view(String kbId, int limit) {
        requireKb(kbId);
        int n = Math.min(Math.max(20, limit), 500);
        // 度数 = 实体在三元组中出现的次数（主语/客体两侧各记一次）
        Map<String, Integer> degree = new HashMap<>();
        tripleMapper.subjectDegree(kbId).forEach(r -> degree.merge(str(r.get("entityId")), ((Number) r.get("cnt")).intValue(), Integer::sum));
        tripleMapper.objectDegree(kbId).forEach(r -> degree.merge(str(r.get("entityId")), ((Number) r.get("cnt")).intValue(), Integer::sum));
        // 前 N 实体（按度数降序；同名次保持稳定序，避免刷新后布局无谓抖动）
        List<String> topIds = degree.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(n)
                .map(Map.Entry::getKey)
                .toList();
        List<Map<String, Object>> nodes = new ArrayList<>();
        if (!topIds.isEmpty()) {
            Map<String, GraphEntity> ents = entityMapper.selectBatchIds(topIds).stream()
                    .collect(Collectors.toMap(GraphEntity::getId, e -> e));
            for (String id : topIds) {
                GraphEntity e = ents.get(id);
                if (e == null) continue;   // 三元组残留但实体行已被清（清图非事务边界）：跳过
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", e.getId());
                m.put("name", e.getName());
                m.put("degree", degree.get(id));
                m.put("mentionCount", e.getMentionCount());
                m.put("type", e.getType() == null || e.getType().isBlank() ? "其他" : e.getType());
                nodes.add(m);
            }
        }
        List<Map<String, Object>> edges = new ArrayList<>();
        if (!nodes.isEmpty()) {
            List<String> nodeIds = nodes.stream().map(m -> String.valueOf(m.get("id"))).toList();
            for (Map<String, Object> r : tripleMapper.aggregateEdges(kbId, nodeIds)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("source", str(r.get("sourceId")));
                m.put("target", str(r.get("targetId")));
                m.put("predicate", str(r.get("predicate")));
                m.put("count", ((Number) r.get("cnt")).intValue());
                edges.add(m);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totals", Map.of("entities", entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>().eq(GraphEntity::getKbId, kbId)),
                "triples", tripleMapper.selectCount(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId))));
        out.put("limit", n);
        out.put("truncated", degree.size() > nodes.size());
        out.put("nodes", nodes);
        out.put("edges", edges);
        return out;
    }

    /**
     * 实体详情（§5 点实体看三元组）：实体的全部三元组（主/客两侧），带来源文档名与知识块定位
     * （chunkId/chunkIndex，前端「查看源块」用）。度数即三元组条数（与 view 的度数同口径）。
     */
    public Map<String, Object> entityDetail(String kbId, String entityId) {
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
            if (t.getDocId() != null) docIds.add(t.getDocId());
            if (t.getChunkId() != null) chunkIds.add(t.getChunkId());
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
        Map<String, Object> out = new LinkedHashMap<>();
        String entityType = e.getType() == null || e.getType().isBlank() ? "其他" : e.getType();
        out.put("entity", Map.of("id", e.getId(), "name", e.getName(), "type", entityType,
                "aliases", parseAliases(e), "mentionCount", e.getMentionCount() == null ? 0 : e.getMentionCount()));
        out.put("degree", ts.size());
        out.put("triples", rows);
        // 两种聚合视图（右栏「按关系类型」「按来源文档」）：前端只做展示，分组口径由服务端定，
        // 免得两处各写一套「空谓词归其他」「空来源归未标注」的规则而慢慢漂移。
        out.put("groupedByPredicate", groupByPredicate(rows));
        out.put("groupedByDoc", groupByDoc(rows));
        return out;
    }

    /**
     * 按谓词聚合：每组 {@code {predicate, count, facts:[{other, otherId, doc, docId, chunkId, chunkIndex}]}}。
     * <p>「other」是关系对端的实体名（当前实体在主语位取宾语，反之取主语），前端不必再判方向。
     * 谓词为空的行归「其他」，不丢数据。组按条数降序、同数按谓词字典序，保证每次刷新顺序稳定。
     */
    private static List<Map<String, Object>> groupByPredicate(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> buckets = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String pred = str(r.get("predicate"));
            buckets.computeIfAbsent(pred.isEmpty() ? "其他" : pred, k -> new ArrayList<>()).add(r);
        }
        List<Map<String, Object>> groups = new ArrayList<>();
        buckets.forEach((pred, list) -> {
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
            g.put("predicate", pred);
            g.put("count", list.size());
            g.put("facts", facts);
            groups.add(g);
        });
        groups.sort(Comparator.<Map<String, Object>>comparingInt(g -> (Integer) g.get("count")).reversed()
                .thenComparing(g -> (String) g.get("predicate")));
        return groups;
    }

    /**
     * 按来源文档聚合：每组 {@code {doc, docId, count, facts:[{predicate, other, otherId, chunkId, chunkIndex}]}}。
     * <p>来源文档不可用的行归「来源文档不可用」组（与右栏文案一致）。组按条数降序，
     * 同数按文档名，保证顺序稳定。
     */
    private static List<Map<String, Object>> groupByDoc(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> buckets = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String doc = str(r.get("doc"));
            buckets.computeIfAbsent(doc.isEmpty() ? "来源文档不可用" : doc, k -> new ArrayList<>()).add(r);
        }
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
        groups.sort(Comparator.<Map<String, Object>>comparingInt(g -> (Integer) g.get("count")).reversed()
                .thenComparing(g -> (String) g.get("doc")));
        return groups;
    }

    /** 空值安全的字符串取值（分组键用） */
    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    /**
     * 实体邻域（§5 搜索定位的兜底）：搜索命中的实体不在默认视图前 N 里时，以它为中心取
     * 一跳邻域子图（该实体的全部三元组聚合），前端整体重渲染为聚焦视图——
     * 与 view() 的 nodes/edges 同构，渲染层零分叉。
     */
    public Map<String, Object> neighbor(String kbId, String entityId) {
        Map<String, Object> detail = entityDetail(kbId, entityId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ts = (List<Map<String, Object>>) detail.get("triples");
        String centerId = entityId;
        Map<String, Integer> degree = new LinkedHashMap<>();
        // 聚合键 (subject,predicate,object) → 边；display 名映射已由 detail 做好（键用实体 id，显示时再换名）
        Map<String, Map<String, Object>> edgeByKey = new LinkedHashMap<>();
        for (Map<String, Object> t : ts) {
            String s = String.valueOf(t.get("subjectId"));
            String o = String.valueOf(t.get("objectId"));
            degree.merge(s, 1, Integer::sum);
            degree.merge(o, 1, Integer::sum);
            String key = s + "|" + t.get("predicate") + "|" + o;
            edgeByKey.computeIfAbsent(key, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("source", s);
                m.put("target", o);
                m.put("predicate", t.get("predicate"));
                m.put("count", 0);
                return m;
            }).merge("count", 1, (a, b) -> ((Number) a).intValue() + ((Number) b).intValue());
        }
        Map<String, String> names = new HashMap<>();
        names.put(centerId, String.valueOf(((Map<?, ?>) detail.get("entity")).get("name")));
        for (Map<String, Object> t : ts) {
            names.put(String.valueOf(t.get("subjectId")), String.valueOf(t.get("subject")));
            names.put(String.valueOf(t.get("objectId")), String.valueOf(t.get("object")));
        }
        Map<String, String> types = new HashMap<>();
        if (!degree.isEmpty()) {
            for (GraphEntity e : entityMapper.selectBatchIds(degree.keySet())) {
                types.put(e.getId(), e.getType() == null || e.getType().isBlank() ? "其他" : e.getType());
            }
        }
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (Map.Entry<String, Integer> en : degree.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", en.getKey());
            m.put("name", names.getOrDefault(en.getKey(), en.getKey()));
            m.put("degree", en.getValue());
            m.put("type", types.getOrDefault(en.getKey(), "其他"));
            nodes.add(m);
        }
        // 中心节点排最前（渲染层可据此给中心实体做视觉强调）
        nodes.sort((a, b) -> centerId.equals(a.get("id")) ? -1 : centerId.equals(b.get("id")) ? 1 : 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("center", Map.of("id", centerId, "name", names.getOrDefault(centerId, centerId),
                "type", types.getOrDefault(centerId, "其他")));
        out.put("nodes", nodes);
        out.put("edges", new ArrayList<>(edgeByKey.values()));
        return out;
    }

    /**
     * 实体搜索（§5 按实体搜索定位）：按显示名/归一名模糊匹配（别名不参与——归一名已覆盖
     * 大小写/全半角差异，别名只影响抽取去重）。命中前 20 个，按提及次数降序。
     */
    public List<Map<String, Object>> search(String kbId, String q) {
        requireKb(kbId);
        String query = q == null ? "" : q.trim();
        if (query.isEmpty()) return List.of();
        List<GraphEntity> hits = entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKbId, kbId)
                .and(w -> w.like(GraphEntity::getName, query).or().like(GraphEntity::getNameNorm, query))
                .orderByDesc(GraphEntity::getMentionCount)
                .last("LIMIT 20"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (GraphEntity e : hits) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.getId());
            m.put("name", e.getName());
            m.put("mentionCount", e.getMentionCount() == null ? 0 : e.getMentionCount());
            out.add(m);
        }
        return out;
    }

    /**
     * 知识块内容（§5 跳转源知识块）：按 chunkId 取块原文 + 所属文档，供实体三元组面板
     * 「查看源块」弹层展示——溯源闭环的最后一跳。跨库 chunkId 一律拒绝（不泄露他库内容）。
     */
    public Map<String, Object> chunk(String kbId, String chunkId) {
        requireKb(kbId);
        if (chunkId == null || chunkId.isBlank()) throw new BizException(404, "知识块不存在");
        Knowledge k = knowledgeMapper.selectById(chunkId);
        if (k == null) throw new BizException(404, "知识块不存在");
        AiDocument doc = k.getDocId() == null ? null : docMapper.selectById(k.getDocId());
        if (doc == null || !kbId.equals(doc.getKbId())) throw new BizException(404, "知识块不存在");
        String content = k.getContent() == null ? "" : k.getContent();
        int max = Math.max(500, configService.getInt(ConfigKeys.GRAPHRAG_CHUNK_VIEW_MAX_CHARS, 4000));
        boolean truncated = content.length() > max;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", k.getId());
        out.put("docId", doc.getId());
        out.put("doc", doc.getFileName());
        out.put("chunkIndex", k.getChunkIndex());
        out.put("title", k.getTitle());
        out.put("titlePath", k.getTitlePath());
        out.put("content", truncated ? content.substring(0, max) : content);
        out.put("truncated", truncated);
        return out;
    }

    private void requireKb(String kbId) {
        if (kbMapper.selectById(kbId) == null) throw new BizException(404, "知识库不存在");
    }

    private GraphEntity requireEntity(String kbId, String entityId) {
        GraphEntity e = entityId == null ? null : entityMapper.selectById(entityId);
        if (e == null || !kbId.equals(e.getKbId())) throw new BizException(404, "实体不存在");
        return e;
    }

    /** 实体别名 JSON → 列表（解析失败/为空返回空列表；展示封顶 8 条，与写入上限一致） */
    private List<String> parseAliases(GraphEntity e) {
        try {
            if (e.getAliases() == null || e.getAliases().isBlank()) return List.of();
            List<String> list = JSON.parseArray(e.getAliases(), String.class);
            return list == null ? List.of() : list.stream().limit(8).toList();
        } catch (Exception ignored) {
            return List.of();
        }
    }

    /** 清空该库图谱（显式动作；开关关闭不删数据） */
    public Map<String, Object> clear(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null) throw new BizException(404, "知识库不存在");
        BuildProgress p = buildProgress.get(kbId);
        if (p != null && p.running) throw new BizException("构建进行中，请等它跑完或稍后再清");
        int t = tripleMapper.delete(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId));
        int e = entityMapper.delete(new LambdaQueryWrapper<GraphEntity>().eq(GraphEntity::getKbId, kbId));
        int x = extractMapper.delete(new LambdaQueryWrapper<GraphExtract>()
                .inSql(GraphExtract::getDocId, "SELECT id FROM c_ai_document WHERE kb_id = '" + kbId.replace("'", "''") + "'"));
        log.info("[GRAPH] 清空图谱（{}）：三元组 {} / 实体 {} / 抽取记录 {}", kbId, t, e, x);
        return Map.of("triples", t, "entities", e);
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
            if (prev != null && chunk.getContentHash() != null && chunk.getContentHash().equals(prev.getContentHash())) {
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
            if (content.length() > 1200) content = content.substring(0, 1200);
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
                            .temperature(0.0)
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
                if (t.chunkIndex < 1 || t.chunkIndex > batch.size()) continue;
                Knowledge src = batch.get(t.chunkIndex - 1);
                if (saveTriple(kbId, src, t)) triples++;
            }
        }
        // 账本：每块一行（uk_chunk；变更块先删后写）
        for (Knowledge c : batch) {
            GraphExtract prev = extractMapper.selectOne(new LambdaQueryWrapper<GraphExtract>()
                    .eq(GraphExtract::getChunkId, c.getId()).last("LIMIT 1"));
            if (prev != null) extractMapper.deleteById(prev.getId());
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
        if (t.isEmpty()) return "其他";
        if (ENTITY_TYPES.contains(t)) return t;
        if (t.contains("人") || t.contains("角色")) return "人物";
        if (t.contains("机构") || t.contains("组织") || t.contains("公司") || t.contains("单位")
                || t.contains("部门") || t.contains("团体")) return "机构";
        if (t.contains("法") || t.contains("条例") || t.contains("条款") || t.contains("制度")) return "法规";
        if (t.contains("产品") || t.contains("系统") || t.contains("软件") || t.contains("功能")
                || t.contains("组件") || t.contains("模块")) return "产品";
        if (t.contains("地点") || t.contains("地区") || t.contains("城市") || t.contains("国家")
                || t.contains("地址")) return "地点";
        if (t.contains("时间") || t.contains("日期") || t.contains("年份")) return "时间";
        if (t.contains("概念") || t.contains("术语") || t.contains("指标") || t.contains("属性")) return "概念";
        return "其他";
    }

    /**
     * 解析 LLM 输出为三元组：容忍 markdown 代码围栏；每块超出 maxPerChunk 的条目丢弃；
     * 主体/客体/谓词超长或为空的丢弃。解析失败返回空列表（调用方整批记 failed）。
     */
    public static List<RawTriple> parseTriples(String answer, int batchCount, int maxPerChunk) {
        List<RawTriple> out = new ArrayList<>();
        if (answer == null || answer.isBlank()) return out;
        String text = answer.trim();
        int start = text.indexOf('[');
        int end = text.lastIndexOf(']');
        if (start < 0 || end <= start) return out;
        try {
            List<Map<String, Object>> arr = JSON.parseArray(text.substring(start, end + 1), (Class<Map<String, Object>>) (Class) Map.class);
            if (arr == null) return out;
            Map<Integer, Integer> perChunk = new HashMap<>();
            for (Map<String, Object> m : arr) {
                if (m == null) continue;
                int chunkIndex = m.get("chunk") instanceof Number n ? n.intValue() : 1;
                String s = str(m.get("s"));
                String p = str(m.get("p"));
                String o = str(m.get("o"));
                if (s.isEmpty() || p.isEmpty() || o.isEmpty()) continue;
                if (s.length() > MAX_ENTITY_CHARS || o.length() > MAX_ENTITY_CHARS || p.length() > MAX_PREDICATE_CHARS) continue;
                int used = perChunk.merge(chunkIndex, 1, Integer::sum);
                if (used > maxPerChunk) continue;   // 每块配额：超出的直接丢（成本闸）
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
        if (norm.isEmpty()) throw new BizException("实体归一后为空");
        String type = canonicalType(rawType);
        GraphEntity existing = entityMapper.selectOne(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKbId, kbId).eq(GraphEntity::getNameNorm, norm).last("LIMIT 1"));
        if (existing != null) {
            existing.setMentionCount((existing.getMentionCount() == null ? 0 : existing.getMentionCount()) + 1);
            if (!existing.getName().equals(rawName)) appendAlias(existing, rawName);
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
                if (aliases.size() >= 8) aliases.remove(0);   // 别名数量上限，防无限膨胀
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
        if (t + x > 0) log.info("[GRAPH] 文档 {} 图谱数据已清理：三元组 {} / 抽取记录 {}", docId, t, x);
    }

    // ==================================================================================================
    // 跨库移动：图谱数据随迁（moveDoc 链路同步调用）
    // ==================================================================================================

    /**
     * 文档跨库移动后图谱随迁（**调用方已把文档 kbId 更新为目标库**，本方法按 docId 读现归属）。
     * 三元组随文档迁入目标库，实体引用重映射：
     * <ul>
     *   <li>目标库已有同归一名实体 → 复用（mention_count 累加本文档三元组的引用次数）；</li>
     *   <li>源库实体不再被其它文档引用 → 整行迁入目标库（id 不变，旧库随之清干净）；</li>
     *   <li>源库实体仍被其它文档引用 → 目标库复制一份（源库保留原行，互不影响）；</li>
     *   <li>目标库已存在同 (主,谓,客) → 随迁三元组作重复丢弃（uk_triple 幂等口径）。</li>
     * </ul>
     * 抽取账本（c_ai_graph_extract）按 doc/chunk 记账、不挂库，无需改动——移动后目标库构建
     * 仍按 content_hash 增量跳过已抽块，不白烧 LLM。
     *
     * @param fromKbId 移动前的归属库（与现归属相同则视为未移动，直接返回）
     * @return moved/deduped/movedEntities/reusedEntities/copiedEntities 计数
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> migrateDocGraph(String docId, String fromKbId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("moved", 0);
        out.put("deduped", 0);
        out.put("movedEntities", 0);
        out.put("reusedEntities", 0);
        out.put("copiedEntities", 0);
        if (docId == null || docId.isBlank()) return out;
        AiDocument doc = docMapper.selectById(docId);
        String toKbId = doc == null ? null : doc.getKbId();
        if (toKbId == null || toKbId.isBlank() || toKbId.equals(fromKbId)) return out;
        List<GraphTriple> triples = tripleMapper.selectList(new LambdaQueryWrapper<GraphTriple>()
                .eq(GraphTriple::getDocId, docId));
        if (triples.isEmpty()) return out;
        Set<String> entityIds = new LinkedHashSet<>();
        Map<String, Integer> refsFromDoc = new HashMap<>();
        for (GraphTriple t : triples) {
            entityIds.add(t.getSubjectId());
            entityIds.add(t.getObjectId());
            refsFromDoc.merge(t.getSubjectId(), 1, Integer::sum);
            refsFromDoc.merge(t.getObjectId(), 1, Integer::sum);
        }
        // 除本文档外，这些实体还被谁引用（任何库、任何文档都算——保守判定，绝不移走仍被引用的行）
        Set<String> stillReferenced = new HashSet<>();
        for (GraphTriple t : tripleMapper.selectList(new LambdaQueryWrapper<GraphTriple>()
                .and(w -> w.isNull(GraphTriple::getDocId).or().ne(GraphTriple::getDocId, docId))
                .and(w -> w.in(GraphTriple::getSubjectId, entityIds).or().in(GraphTriple::getObjectId, entityIds)))) {
            stillReferenced.add(t.getSubjectId());
            stillReferenced.add(t.getObjectId());
        }
        Map<String, String> remap = new HashMap<>();   // 源实体 id → 目标实体 id
        for (GraphEntity e : entityMapper.selectBatchIds(entityIds)) {
            if (toKbId.equals(e.getKbId())) {          // 已在目标库（历史混挂数据）：原样复用
                remap.put(e.getId(), e.getId());
                continue;
            }
            GraphEntity target = entityMapper.selectOne(new LambdaQueryWrapper<GraphEntity>()
                    .eq(GraphEntity::getKbId, toKbId).eq(GraphEntity::getNameNorm, e.getNameNorm()).last("LIMIT 1"));
            if (target != null) {
                int add = refsFromDoc.getOrDefault(e.getId(), 0);
                if (add > 0) {
                    target.setMentionCount((target.getMentionCount() == null ? 0 : target.getMentionCount()) + add);
                    entityMapper.updateById(target);
                }
                remap.put(e.getId(), target.getId());
                out.merge("reusedEntities", 1, (a, b) -> (Integer) a + (Integer) b);
            } else if (stillReferenced.contains(e.getId())) {
                GraphEntity copy = new GraphEntity();  // 共享实体：目标库复制一份，源库保留
                copy.setId(UUID.randomUUID().toString());
                copy.setKbId(toKbId);
                copy.setName(e.getName());
                copy.setNameNorm(e.getNameNorm());
                copy.setAliases(e.getAliases());
                copy.setType(e.getType());
                copy.setMentionCount(refsFromDoc.getOrDefault(e.getId(), 0));
                copy.setCreateTime(LocalDateTime.now());
                entityMapper.insert(copy);
                remap.put(e.getId(), copy.getId());
                out.merge("copiedEntities", 1, (a, b) -> (Integer) a + (Integer) b);
            } else {
                entityMapper.update(null, new LambdaUpdateWrapper<GraphEntity>()   // 独占实体：整行迁入
                        .eq(GraphEntity::getId, e.getId())
                        .set(GraphEntity::getKbId, toKbId));
                remap.put(e.getId(), e.getId());
                out.merge("movedEntities", 1, (a, b) -> (Integer) a + (Integer) b);
            }
        }
        // 目标库现存边键一次载入（只按迁入实体的目标 id 过滤，量有界），避免逐条 count
        Set<String> targetKeys = new HashSet<>();
        Set<String> targetSubjectIds = new HashSet<>(remap.values());
        if (!targetSubjectIds.isEmpty()) {
            for (GraphTriple t : tripleMapper.selectList(new LambdaQueryWrapper<GraphTriple>()
                    .select(GraphTriple::getSubjectId, GraphTriple::getPredicate, GraphTriple::getObjectId)
                    .eq(GraphTriple::getKbId, toKbId).in(GraphTriple::getSubjectId, targetSubjectIds))) {
                targetKeys.add(t.getSubjectId() + "|" + t.getPredicate() + "|" + t.getObjectId());
            }
        }
        int moved = 0, deduped = 0;
        for (GraphTriple t : triples) {
            String s = remap.getOrDefault(t.getSubjectId(), t.getSubjectId());
            String o = remap.getOrDefault(t.getObjectId(), t.getObjectId());
            String key = s + "|" + t.getPredicate() + "|" + o;
            if (!t.getKbId().equals(toKbId) && !targetKeys.add(key)) {   // 目标库（或本批）已有同边：随迁行作重复删
                tripleMapper.deleteById(t.getId());
                deduped++;
                continue;
            }
            tripleMapper.update(null, new LambdaUpdateWrapper<GraphTriple>()
                    .eq(GraphTriple::getId, t.getId())
                    .set(GraphTriple::getKbId, toKbId)
                    .set(GraphTriple::getSubjectId, s)
                    .set(GraphTriple::getObjectId, o));
            moved++;
        }
        out.put("moved", moved);
        out.put("deduped", deduped);
        if (moved + deduped > 0) {
            log.info("[GRAPH] 文档 {} 图谱随迁: {} → {}（三元组迁 {} / 去重删 {} / 实体 迁{} 复用{} 复制{}）",
                    docId, fromKbId, toKbId, moved, deduped,
                    out.get("movedEntities"), out.get("reusedEntities"), out.get("copiedEntities"));
        }
        return out;
    }

    /**
     * 存量修复（管理员显式动作）：修复上线前被移动过的文档——三元组/实体仍挂在旧库。
     * 扫「三元组 kb_id ≠ 所属文档现 kb_id」的文档，逐文档走与移动链路同一套 {@link #migrateDocGraph}。
     * 幂等：修复后再跑查不出不一致行，计数全 0。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> repairMovedDocsGraph() {
        List<Map<String, Object>> mismatches = tripleMapper.mismatchedDocKbPairs();
        List<Map<String, Object>> details = new ArrayList<>();
        Map<String, String> firstFromKbByDoc = new LinkedHashMap<>();
        for (Map<String, Object> r : mismatches) {
            firstFromKbByDoc.putIfAbsent(str(r.get("docId")), str(r.get("fromKbId")));
        }
        for (Map.Entry<String, String> en : firstFromKbByDoc.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("docId", en.getKey());
            m.putAll(migrateDocGraph(en.getKey(), en.getValue()));
            details.add(m);
        }
        log.info("[GRAPH] 存量图谱归属修复：不一致文档 {} 个", firstFromKbByDoc.size());
        return Map.of("docs", firstFromKbByDoc.size(), "details", details);
    }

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
        if (hits == null || hits.isEmpty()) return hits;
        // 开启了 GraphRAG 的库（与本次检索范围求交）
        List<KnowledgeBase> graphKbs = kbMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getGraphEnabled, 1));
        if (graphKbs.isEmpty()) return hits;
        Set<String> scope = graphKbs.stream().map(KnowledgeBase::getId).collect(Collectors.toSet());
        if (kbIds != null && !kbIds.isEmpty()) {
            scope.retainAll(kbIds);
        }
        // 库级权限收口：graph_enabled 只说明「哪些库开了图谱」，不说明这一轮的用户看得见它们。
        // 不与可见库求交的话，kbIds 为空（非围墙轮）时 scope 就是全平台开了图谱的库——别人的
        // 私有库会经三元组扩进本轮上下文。判定与主检索同一来源（ResourceVisibilityService）；
        // 查不了就放弃本轮扩展（fail-closed，宁少扩不越权），无请求身份的线程按 SYSTEM 判定同口径。
        Set<String> visibleKbIds = visibleKbIdsOf();
        if (visibleKbIds == null) return hits;
        scope.retainAll(visibleKbIds);
        if (scope.isEmpty()) return hits;
        // 库级图扩展上限（全局槽位已退役 2026-11-14）：多库轮取参与库最大值，与召回量两键同口径；
        // 未配/非法值回落内置默认，显式 0=不扩展
        int expandTopK = graphKbs.stream().filter(kb -> scope.contains(kb.getId()))
                .mapToInt(kb -> {
                    String v = KbParamCodec.parse(kb.getQueryParams()).get(KbParamCodec.GRAPH_EXPAND_TOP_K);
                    if (v == null) return ConfigDefaults.GRAPH_EXPAND_TOP_K;
                    try {
                        return Math.max(0, Integer.parseInt(v));
                    } catch (NumberFormatException e) {
                        return ConfigDefaults.GRAPH_EXPAND_TOP_K;
                    }
                })
                .max()
                .orElse(ConfigDefaults.GRAPH_EXPAND_TOP_K);
        if (expandTopK == 0) return hits;

        Set<String> existingKIds = hits.stream().map(HybridRetrievalService.Hit::knowledgeId)
                .filter(Objects_::nonBlank).collect(Collectors.toSet());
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
                if (matched >= 3) break;   // 每个命中块最多触发 3 个实体（防长文本海量匹配）
                if (e.getName() == null || e.getName().length() < 2) continue;
                if ((content.contains(e.getName()) || title.contains(e.getName()))
                        && score > triggerEntityScore.getOrDefault(e.getId(), 0.0)) {
                    triggerEntityScore.put(e.getId(), score);
                    matched++;
                }
            }
        }
        if (triggerEntityScore.isEmpty()) return hits;
        // 一跳三元组
        List<GraphTriple> triples = tripleMapper.selectList(new LambdaQueryWrapper<GraphTriple>()
                .in(GraphTriple::getKbId, scope)
                .and(qw -> qw.in(GraphTriple::getSubjectId, triggerEntityScore.keySet())
                        .or().in(GraphTriple::getObjectId, triggerEntityScore.keySet()))
                .last("LIMIT 100"));
        if (triples.isEmpty()) return hits;
        // 三元组 → 源块（真实块），按「两端实体触发分最高值 × 0.9」衰减，去重、封顶
        List<GraphTriple> picked = triples.stream()
                .sorted((a, b) -> Double.compare(
                        Math.max(triggerEntityScore.getOrDefault(b.getSubjectId(), 0.0), triggerEntityScore.getOrDefault(b.getObjectId(), 0.0)),
                        Math.max(triggerEntityScore.getOrDefault(a.getSubjectId(), 0.0), triggerEntityScore.getOrDefault(a.getObjectId(), 0.0))))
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
            if (added.size() >= expandTopK) break;
            if (t.getChunkId() == null || existingKIds.contains(t.getChunkId()) || added.containsKey(t.getChunkId())) continue;
            Knowledge chunk = chunkById.get(t.getChunkId());
            if (chunk == null || (chunk.getStatus() != null && chunk.getStatus() == 1)) continue;
            if (t.getKbId() != null && !scope.contains(t.getKbId())) continue;
            String docId = chunk.getDocId() == null ? "" : String.valueOf(chunk.getDocId()).trim();
            if (!docId.isEmpty() && !allowedDocKb.containsKey(docId)) continue;
            double origin = Math.max(triggerEntityScore.getOrDefault(t.getSubjectId(), 0.0),
                    triggerEntityScore.getOrDefault(t.getObjectId(), 0.0));
            if (origin <= 0) continue;
            double score = origin * 0.9;
            List<String> images = List.of();
            try {
                if (chunk.getImages() != null && !chunk.getImages().isBlank()) images = JSON.parseArray(chunk.getImages(), String.class);
            } catch (Exception ignored) {
            }
            // 归属库回填：分域门/重排收敛/引用展示都按命中块 kbId 取参数，缺失会被当成“无库归属”回落内置默认。
            // 以文档当前所属库为准（文档移动后图谱数据随迁，但文档行才是归属真源）；取不到再退三元组所属库。
            String chunkKbId = docId.isEmpty() ? null : allowedDocKb.get(docId);
            if (chunkKbId == null || chunkKbId.isBlank()) chunkKbId = t.getKbId();
            added.put(chunk.getId(), new HybridRetrievalService.Hit(
                    chunk.getId(), chunk.getDocId(), chunk.getTitle(), chunk.getContent(), images,
                    score, chunk.getChunkIndex(), chunk.getTitlePath(), null, chunkKbId));
        }
        if (added.isEmpty()) return hits;
        if (diag != null) diag.addGraphExpanded(added.size());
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
        if (docIds.isEmpty()) return Map.of();
        try {
            ResourceVisibilityService.Principal p = new ResourceVisibilityService.Principal(
                    com.wenqu.ai.util.RequestUser.uid(), com.wenqu.ai.util.RequestUser.departmentId(),
                    com.wenqu.ai.util.RequestUser.role());
            Map<String, String> allowed = new HashMap<>();
            for (AiDocument d : docMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                    .in(AiDocument::getId, docIds))) {
                if (d.getStatus() == null || d.getStatus() != 0) continue;
                if (d.getDeleted() != null && d.getDeleted() != 0) continue;
                if (!f.accepts(d, d.getKbId())) continue;
                allowed.put(String.valueOf(d.getId()), d.getKbId());
            }
            return allowed;
        } catch (Exception e) {
            log.error("[FAIL-LOUD] 图扩展文档权限判定失败，候选块全部放弃（fail-closed）: {}", e.getMessage());
            return Map.of();
        }
    }

    /** blank 判断小工具（避免为了两个方法引入 Commons Lang） */
    static final class Objects_ {
        static boolean nonBlank(String s) { return s != null && !s.isBlank(); }
    }

    private boolean isGraphOn(KnowledgeBase kb) {
        return kb.getGraphEnabled() != null && kb.getGraphEnabled() == 1;
    }
}
