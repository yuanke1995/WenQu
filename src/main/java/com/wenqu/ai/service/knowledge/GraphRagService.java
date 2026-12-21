package com.wenqu.ai.service.knowledge;

import com.wenqu.ai.vo.graph.GraphBuildVo;
import com.wenqu.ai.vo.graph.GraphChunkVo;
import com.wenqu.ai.vo.graph.GraphClearVo;
import com.wenqu.ai.vo.graph.GraphEntityDetailVo;
import com.wenqu.ai.vo.graph.GraphNeighborVo;
import com.wenqu.ai.vo.graph.GraphRebuildTypesVo;
import com.wenqu.ai.vo.graph.GraphSearchHitVo;
import com.wenqu.ai.vo.graph.GraphStatusVo;
import com.wenqu.ai.vo.graph.GraphTriplesVo;
import com.wenqu.ai.vo.graph.GraphViewVo;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import com.wenqu.ai.service.retrieval.RetrievalFilter;
import com.wenqu.ai.service.retrieval.HybridRetrievalService;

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
 * <p>本类为对外的门面，具体职责已拆给抽取/构建/查询/扩展协作者。
 *
 * @author yuanke
 */
@Service
public class GraphRagService {

    /** 实体/谓词长度上限（超长即弃——LLM 偶发输出整段话当实体，直接挡在入库前） */
    static final int MAX_ENTITY_CHARS = GraphRagTripleCodec.MAX_ENTITY_CHARS;
    static final int MAX_PREDICATE_CHARS = GraphRagTripleCodec.MAX_PREDICATE_CHARS;

    private final GraphRagExtractor extractor;
    private final GraphRagBuildService buildService;
    private final GraphRagQueryService queryService;
    private final GraphRagExpansionService expansionService;

    public GraphRagService(GraphRagExtractor extractor, GraphRagBuildService buildService,
                           GraphRagQueryService queryService, GraphRagExpansionService expansionService) {
        this.extractor = extractor;
        this.buildService = buildService;
        this.queryService = queryService;
        this.expansionService = expansionService;
    }

    /** 构建进度快照（status 端点用） */
    public static final class BuildProgress {
        public volatile boolean running;
        public volatile int total;
        public final AtomicInteger done = new AtomicInteger();
        public final AtomicInteger failed = new AtomicInteger();
        public volatile int extracted;
        public volatile String startedAt;
    }

    // ======================
    // 归一（静态可测）
    // ======================

    /** 实体归一：去所有空白 + 全角转半角 + 小写。中文实体同一写法的常见变体都收敛到这一个键 */
    public static String normalize(String name) {
        return GraphRagTripleCodec.normalize(name);
    }

    // ======================
    // 抽取管线（解析完成钩子 / 手动构建共用）
    // ======================

    /** 解析成功钩子（DocumentService 调用）：开关开启才投异步任务；uid/role 捕获自触发者（个人级模型判权用） */
    public void onDocParsed(String docId, String uid, String role) {
        buildService.onDocParsed(docId, uid, role);
    }

    /** 手动构建（存量回溯）：整库逐文档串行抽取，进度内存可查；重复触发 fail-loud */
    public GraphBuildVo build(String kbId) {
        return buildService.build(kbId);
    }

    /**
     * 补全实体类型（数据层迁移）：清空本库抽取账本后强制重建，让旧实体重新走带 st/ot 的抽取 prompt。
     * 只在用户显式触发时执行——会重新消耗抽取模型额度，不能混进普通构建的增量逻辑。
     */
    public GraphRebuildTypesVo rebuildTypes(String kbId) {
        return buildService.rebuildTypes(kbId);
    }

    public GraphStatusVo status(String kbId) {
        return buildService.status(kbId);
    }

    /** 三元组浏览（带实体名与溯源文档名，分页；图视图一次拉大批——size 上限放宽到 500） */
    public GraphTriplesVo triples(String kbId, int page, int size) {
        return queryService.triples(kbId, page, size);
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
        return queryService.view(kbId, limit);
    }

    /**
     * 实体详情（§5 点实体看三元组）：实体的全部三元组（主/客两侧），带来源文档名与知识块定位
     * （chunkId/chunkIndex，前端「查看源块」用）。度数即三元组条数（与 view 的度数同口径）。
     */
    public GraphEntityDetailVo entityDetail(String kbId, String entityId) {
        return queryService.entityDetail(kbId, entityId);
    }

    /**
     * 实体邻域（§5 搜索定位的兜底）：搜索命中的实体不在默认视图前 N 里时，以它为中心取
     * 一跳邻域子图（该实体的全部三元组聚合），前端整体重渲染为聚焦视图——
     * 与 view() 的 nodes/edges 同构，渲染层零分叉。
     */
    public GraphNeighborVo neighbor(String kbId, String entityId) {
        return queryService.neighbor(kbId, entityId);
    }

    /**
     * 实体搜索（§5 按实体搜索定位）：按显示名/归一名模糊匹配（别名不参与——归一名已覆盖
     * 大小写/全半角差异，别名只影响抽取去重）。命中前 20 个，按提及次数降序。
     */
    public List<GraphSearchHitVo> search(String kbId, String q) {
        return queryService.search(kbId, q);
    }

    /**
     * 知识块内容（§5 跳转源知识块）：按 chunkId 取块原文 + 所属文档，供实体三元组面板
     * 「查看源块」弹层展示——溯源闭环的最后一跳。跨库 chunkId 一律拒绝（不泄露他库内容）。
     */
    public GraphChunkVo chunk(String kbId, String chunkId) {
        return queryService.chunk(kbId, chunkId);
    }

    /** 清空该库图谱（显式动作；开关关闭不删数据）；三元组/实体/抽取记录同事务，不留悬空边 */
    public GraphClearVo clear(String kbId) {
        return buildService.clear(kbId);
    }

    /**
     * 单文档抽取（对账式）：块在账本且哈希一致 → 跳过；块消失 → 连带清三元组；新/变更块 → 批抽。
     *
     * @return 本次新抽出的三元组条数
     */
    int extractDoc(String docId, String kbId, String uid, String role) {
        return extractor.extractDoc(docId, kbId, uid, role);
    }

    /** 抽取结果 record（静态可测：JSON 解析与每块配额在此收口） */
    public record RawTriple(int chunkIndex, String subject, String subjectType,
                            String predicate, String object, String objectType) {}

    /** 模型可能给近义类型（组织/公司/法律/系统…）：收敛到 8 个标准类，判断不了归「其他」 */
    static String canonicalType(String raw) {
        return GraphRagTripleCodec.canonicalType(raw);
    }

    /**
     * 解析 LLM 输出为三元组：容忍 markdown 代码围栏；每块超出 maxPerChunk 的条目丢弃；
     * 主体/客体/谓词超长或为空的丢弃。解析失败返回空列表（调用方整批记 failed）。
     */
    public static List<RawTriple> parseTriples(String answer, int batchCount, int maxPerChunk) {
        return GraphRagTripleCodec.parseTriples(answer, batchCount, maxPerChunk);
    }

    /** 文档删除钩子：该文档的三元组与抽取记录随删（实体保留——无三元组引用的实体不参与图扩展，无害） */
    public void onDocDeleted(String docId) {
        buildService.onDocDeleted(docId);
    }

    // ======================

    // ======================
    // 检索图扩展（一跳）
    // ======================

    /**
     * 主检索收口处的图扩展：命中块内容匹配实体 → 一跳三元组 → 反查真实知识块并入（衰减分 ×0.9）。
     * 开关按 kbIds 里 graph_enabled=1 的库生效；没开或无命中原样返回。
     */
    public List<HybridRetrievalService.Hit> expand(List<HybridRetrievalService.Hit> hits,
                                                   Collection<String> kbIds,
                                                   HybridRetrievalService.RetrievalDiag diag) {
        return expansionService.expand(hits, kbIds, diag);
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
        return expansionService.expand(hits, kbIds, diag, filter);
    }

    /** blank 判断小工具（避免为了两个方法引入 Commons Lang） */
    static final class BlankCheck {
        static boolean nonBlank(String s) { return s != null && !s.isBlank(); }
    }
}
