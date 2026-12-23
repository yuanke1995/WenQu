package com.wenqu.ai.service.knowledge;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.wenqu.ai.common.BizException;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.mapper.GraphEntityMapper;
import com.wenqu.ai.mapper.GraphExtractMapper;
import com.wenqu.ai.mapper.GraphTripleMapper;
import com.wenqu.ai.mapper.KnowledgeBaseMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.model.GraphEntity;
import com.wenqu.ai.model.GraphExtract;
import com.wenqu.ai.model.GraphTriple;
import com.wenqu.ai.model.KnowledgeBase;
import com.wenqu.ai.service.task.TaskChannels;
import com.wenqu.ai.service.task.TaskEventHub;
import com.wenqu.ai.thread.ThreadPoolManager;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.graph.GraphBuildVo;
import com.wenqu.ai.vo.graph.GraphClearVo;
import com.wenqu.ai.vo.graph.GraphRebuildTypesVo;
import com.wenqu.ai.vo.graph.GraphStatusVo;
import lombok.extern.slf4j.Slf4j;

/**
 * GraphRAG 构建/状态/清理协作者：解析完成异步抽取、手动存量构建与进度、补全类型重建、清图与删除钩子。
 *
 * <p>从 {@link GraphRagService} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Service
public class GraphRagBuildService {

    private final GraphEntityMapper entityMapper;
    private final GraphTripleMapper tripleMapper;
    private final GraphExtractMapper extractMapper;
    private final KnowledgeBaseMapper kbMapper;
    private final AiDocumentMapper docMapper;
    private final GraphRagExtractor extractor;
    private final TaskEventHub eventHub;

    /** 构建进度（内存即可：重启丢进度重新点按钮即可，不值得为它建表） */
    private final Map<String, GraphRagService.BuildProgress> buildProgress = new ConcurrentHashMap<>();

    public GraphRagBuildService(GraphEntityMapper entityMapper, GraphTripleMapper tripleMapper,
                                GraphExtractMapper extractMapper, KnowledgeBaseMapper kbMapper,
                                AiDocumentMapper docMapper, GraphRagExtractor extractor,
                                TaskEventHub eventHub) {
        this.entityMapper = entityMapper;
        this.tripleMapper = tripleMapper;
        this.extractMapper = extractMapper;
        this.kbMapper = kbMapper;
        this.docMapper = docMapper;
        this.extractor = extractor;
        this.eventHub = eventHub;
    }

    /** 解析成功钩子（DocumentService 调用）：开关开启才投异步任务；uid/role 捕获自触发者（个人级模型判权用） */
    public void onDocParsed(String docId, String uid, String role) {
        try {
            AiDocument doc = docMapper.selectById(docId);
            if (doc == null || doc.getKbId() == null || doc.getKbId().isBlank()){ return; }
            KnowledgeBase kb = kbMapper.selectById(doc.getKbId());
            if (kb == null || !isGraphOn(kb)){ return; }
            ThreadPoolManager.execute(() -> {
                try {
                    extractor.extractDoc(docId, doc.getKbId(), uid, role);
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
        GraphRagService.BuildProgress progress = buildProgress.get(kbId);
        if (progress != null && progress.running) {
            throw new BizException("该库的图谱构建正在进行中（" + progress.done.get() + "/" + progress.total + "），请等它跑完");
        }
        List<AiDocument> docs = docMapper.selectList(new LambdaQueryWrapper<AiDocument>()
                .eq(AiDocument::getKbId, kbId).eq(AiDocument::getStatus, 0));
        GraphRagService.BuildProgress p = new GraphRagService.BuildProgress();
        p.running = true;
        p.total = docs.size();
        p.startedAt = LocalDateTime.now().toString();
        buildProgress.put(kbId, p);
        // 身份兜底：抽取模型判权按库主（extractDoc 内解析）；库主缺失时才回落到触发者身份
        String uid = RequestUser.uid();
        String role = RequestUser.role();
        boolean submitted = ThreadPoolManager.execute(() -> runBuild(kbId, docs, uid, role, p));
        if (!submitted) {
            // 提交被拒（队列满/池关闭）时 lambda 永不执行，finally 里的复位够不着——不摘掉就是
            // 该库永久显示「构建中」、再点构建永远被拒
            buildProgress.remove(kbId);
            throw new BizException("线程池繁忙，图谱构建未能启动，请稍后再试");
        }
        return new GraphBuildVo(true, docs.size());
    }

    /** 构建任务体：逐文档串行抽取并维护进度，结束复位 running。 */
    private void runBuild(String kbId, List<AiDocument> docs, String uid, String role,
                          GraphRagService.BuildProgress p) {
        try {
            for (AiDocument d : docs) {
                try {
                    p.extracted += extractor.extractDoc(d.getId(), kbId, uid, role);
                } catch (Exception e) {
                    p.failed.incrementAndGet();
                    log.warn("[GRAPH] 构建：文档 {} 抽取失败: {}", d.getId(), e.getMessage());
                } finally {
                    p.done.incrementAndGet();
                    publish(kbId, p, true);
                }
            }
        } finally {
            p.running = false;
            publish(kbId, p, false);
            log.info("[GRAPH] 构建（{}）完成：{}/{} 文档，三元组增量 {}，失败 {}",
                    kbId, p.done.get(), p.total, p.extracted, p.failed.get());
        }
    }

    private void publish(String kbId, GraphRagService.BuildProgress p, boolean building) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kbId", kbId);
        payload.put("building", building);
        payload.put("done", p.done.get());
        payload.put("total", p.total);
        payload.put("failed", p.failed.get());
        eventHub.publish(TaskChannels.graph(kbId), "graph", payload);
    }

    /**
     * 补全实体类型（数据层迁移）：清空本库抽取账本后强制重建，让旧实体重新走带 st/ot 的抽取 prompt。
     * 只在用户显式触发时执行——会重新消耗抽取模型额度，不能混进普通构建的增量逻辑。
     */
    public GraphRebuildTypesVo rebuildTypes(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null){ throw new BizException(404, "知识库不存在"); }
        if (!isGraphOn(kb)){ throw new BizException("请先开启该知识库的 GraphRAG 开关"); }
        GraphRagService.BuildProgress progress = buildProgress.get(kbId);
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
        GraphRagService.BuildProgress p = buildProgress.get(kbId);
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

    /** 清空该库图谱（显式动作；开关关闭不删数据）；三元组/实体/抽取记录同事务，不留悬空边 */
    @Transactional(rollbackFor = Exception.class)
    public GraphClearVo clear(String kbId) {
        KnowledgeBase kb = kbMapper.selectById(kbId);
        if (kb == null){ throw new BizException(404, "知识库不存在"); }
        GraphRagService.BuildProgress p = buildProgress.get(kbId);
        if (p != null && p.running){ throw new BizException("构建进行中，请等它跑完或稍后再清"); }
        int t = tripleMapper.delete(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getKbId, kbId));
        int e = entityMapper.delete(new LambdaQueryWrapper<GraphEntity>().eq(GraphEntity::getKbId, kbId));
        int x = extractMapper.delete(new LambdaQueryWrapper<GraphExtract>()
                .inSql(GraphExtract::getDocId, "SELECT id FROM c_ai_document WHERE kb_id = '"
                        + kbId.replace("'", "''") + "'"));
        log.info("[GRAPH] 清空图谱（{}）：三元组 {} / 实体 {} / 抽取记录 {}", kbId, t, e, x);
        return new GraphClearVo(t, e);
    }

    /** 文档删除钩子：该文档的三元组与抽取记录随删（实体保留——无三元组引用的实体不参与图扩展，无害） */
    public void onDocDeleted(String docId) {
        int t = tripleMapper.delete(new LambdaQueryWrapper<GraphTriple>().eq(GraphTriple::getDocId, docId));
        int x = extractMapper.delete(new LambdaQueryWrapper<GraphExtract>().eq(GraphExtract::getDocId, docId));
        if (t + x > 0){ log.info("[GRAPH] 文档 {} 图谱数据已清理：三元组 {} / 抽取记录 {}", docId, t, x); }
    }

    private static boolean isGraphOn(KnowledgeBase kb) {
        return kb.getGraphEnabled() != null && kb.getGraphEnabled() == 1;
    }
}
