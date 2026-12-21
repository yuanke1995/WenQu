package com.wenqu.ai.service.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.AiDocumentMapper;
import com.wenqu.ai.model.AiDocument;
import com.wenqu.ai.vo.document.DocumentHealthVo;
import com.wenqu.ai.vo.document.DocumentVersionVo;
import com.wenqu.ai.vo.document.ParseDeadTaskVo;
import com.wenqu.ai.vo.document.ParseQueueStatsVo;
import com.wenqu.ai.model.Knowledge;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 文档管理服务
 * 上传（解析器声明格式：docx/pdf/xlsx/ppt/pptx/txt/md/csv 等）→ 异步解析分块 → 向量化存 Redis → 元数据存 MySQL
 * 状态流转：2 解析中 → 0 生效 / 3 解析失败（fail_reason）
 * 一致性：解析/向量失败主动补偿清理（删向量+MySQL+图片），避免孤儿数据
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentService {


    private final AiDocumentMapper documentMapper;

    /** 解析队列查询入口（见 DocumentQueueViewService） */
    private final DocumentQueueViewService queueView;

    /** 重解析入口（见 DocumentReparseService） */
    private final DocumentReparseService reparseService;

    /** 回收站与彻底删除（见 DocumentRecycleService） */
    private final DocumentRecycleService recycleService;
    /** 版本快照与回滚（见 DocumentVersionService） */
    private final DocumentVersionService versionService;

    /** 向量写入/重建/迁移/附加索引清理（见 DocumentVectorOps） */
    private final DocumentVectorOps vectorOps;

    /** 源文件/图片文件存取与清理（见 DocumentFileStore） */
    private final DocumentFileStore fileStore;

    /** 只读统计聚合（见 DocumentStatsService） */
    private final DocumentStatsService statsService;

    /** 知识块/标签写操作（见 DocumentChunkService） */
    private final DocumentChunkService chunkService;

    /** 入库链路：上传/导入/替换/网页刷新（见 DocumentIngestService） */
    private final DocumentIngestService ingestService;

    /** 解析执行链路（见 DocumentParsePipeline） */
    private final DocumentParsePipeline parsePipeline;


    /**
     * 取源文件供下载（个人文件区：用户上传的原始文件可取回）。
     * 文档不存在或源文件缺失（旧数据未保留）时抛可读业务异常。
     */
    public DocumentFileStore.SourceFile sourceFileForDownload(String docId) {
        return fileStore.sourceFileForDownload(docId);
    }

    // ==================== 向量相关公开入口（门面委托，实现见 DocumentVectorOps） ====================

    /** 单知识块向量化并入库（供手动新增/编辑知识块复用；embedding 失败降级返回 false，不阻断入库） */
    public boolean embedAndStore(Knowledge k, String content) {
        return vectorOps.embedAndStore(k, content);
    }

    /** 按库重嵌入（异步）：知识库切换/清空绑定向量模型后调用 */
    public void reembedKbAsync(String kbId, List<String> docIds, String oldRef, String newRef) {
        vectorOps.reembedKbAsync(kbId, docIds, oldRef, newRef);
    }

    /** 同模型重建本库向量（异步，运维用） */
    public void rebuildKbVectorsAsync(String kbId) {
        vectorOps.rebuildKbVectorsAsync(kbId);
    }

    /** 单文档跨库向量迁移（异步）：两库向量模型不同时调用 */
    public void migrateDocAsync(String docId, String fromKbId, String toKbId) {
        vectorOps.migrateDocAsync(docId, fromKbId, toKbId);
    }

    /** 内容指纹（重解析增量对比、知识块编辑维护用） */
    public String contentHash(String title, String content) {
        return DocumentTextUtils.contentHash(title, content);
    }

    public String contentHash(String title, String titlePath, String content, List<String> images) {
        return DocumentTextUtils.contentHash(title, titlePath, content, images);
    }

    // ==================== 回收站公开入口（门面委托，实现见 DocumentRecycleService） ====================

    /** 删除文档（生效中→回收站；解析中→直接物理清除） */
    public void delete(String docId) {
        recycleService.delete(docId);
    }

    /** 回收站列表（kbId 空=全部） */
    public List<AiDocument> recycleList(String kbId) {
        return recycleService.recycleList(kbId);
    }

    /** 回收站取单条（供控制器做管理权校验） */
    public AiDocument getRecycled(String docId) {
        return recycleService.getRecycled(docId);
    }

    /** 从回收站恢复 */
    public void restore(String docId) {
        recycleService.restore(docId);
    }

    /** 彻底删除（物理清除） */
    public void purge(String docId) {
        recycleService.purge(docId);
    }

    /** 级联彻底删除某个知识库的全部文档 */
    public void purgeByKb(String kbId) {
        recycleService.purgeByKb(kbId);
    }

    // ==================== 版本公开入口（门面委托，实现见 DocumentVersionService） ====================

    /** 文档版本列表（倒序） */
    public List<DocumentVersionVo> listVersions(String docId) {
        return versionService.listVersions(docId);
    }

    /** 回滚到指定版本 */
    public void rollback(String docId, int version) {
        versionService.rollback(docId, version);
    }


    public void setTags(String docId, String tags) {
        chunkService.setTags(docId, tags);
    }

    /** 文档解析任务队列：上传/重解析只登记任务，执行由队列扫描器抢占（队列满不丢任务、失败自动退避重试） */
    private final ParseQueueService parseQueue;
    /** 默认库识别与 kb 归属归一（见 DocumentKbResolver） */
    private final DocumentKbResolver kbResolver;


    /** 全量重嵌入分布式锁 key：持有期间所有实例的向量检索路跳过（降级关键词路），避免命中半成品索引 */
    public static final String REEMBED_LOCK_KEY = "wenqu:reembed:lock";

    /**
     * 文档解析走「持久化任务队列 + 扫描器抢占」（见 {@link ParseQueueService}）：上传只登记任务，
     * worker 池与扫描器都在 ParseQueueService 里，本类不自建解析线程池。
     * 并发上限 parse.concurrency，下游 OCR / 视觉 / embedding 另有闸门限流（改并发前先看那几处）。
     */

    public AiDocument upload(MultipartFile file, String description, String kbId, String visionRef) throws Exception {
        return upload(file, description, kbId, visionRef, false);
    }

    public AiDocument upload(MultipartFile file, String description, String kbId, String visionRef,
                             boolean force) throws Exception {
        return ingestService.upload(file, description, kbId, visionRef, force);
    }


    public AiDocument importFromUrl(String url, String description, String kbId) throws Exception {
        return ingestService.importFromUrl(url, description, kbId);
    }


    public AiDocument ingestText(String title, String content, String kbId, String mode,
        String docId) throws Exception {
        return ingestService.ingestText(title, content, kbId, mode, docId);
    }

    /** 单次扫描最多触发的刷新数（防一次积压打满抓取/解析链路） */
    private static final int WEB_REFRESH_SCAN_LIMIT = 20;

    public int refreshDueWebSources() {
        return ingestService.refreshDueWebSources();
    }


    public void setRefreshConfig(String docId, int autoRefresh, String cron) {
        ingestService.setRefreshConfig(docId, autoRefresh, cron);
    }


    // ==================== 附加索引（QA 问法 + 父子子块）统一清理/恢复 ====================


    /** 文档行读取（跨库向量迁移判断用；不存在返回 null） */
    public AiDocument getDoc(String docId) {
        return docId == null || docId.isBlank() ? null : documentMapper.selectById(docId);
    }


    /**
     * 知识库解析参数白名单（本库级覆盖项；平台默认值取设置页当前值或 ConfigDefaults 常量）。
     * <p>public：知识库新建表单的"默认值模板"端点需要按同一白名单取生效默认值（见 KnowledgeBaseController）。
     */
    public static final Set<String> PARSE_PARAM_KEYS = Set.of(
            "chunk.maxSize", "chunk.overlap", "chunk.maxChunks", "chunk.maxImages",
            "chunk.structural", "chunk.structuralRatio", "chunk.headingDepth",
            "parse.qaEnabled", "parse.qaPerChunk", "parse.childEnabled", "parse.childSize",
            "parse.ocrEngine", "parse.ocrMinText", "parse.ocrDpi");

    /**
     * 白名单里平台层为固定常量的键 → schema tips 里的文案名：
     * 这些参数只在库级开放，schema 字段清单里没有定义，问号文案按本映射直接取 tips 原文
     * （见 KnowledgeBaseController.paramTips），避免两处解释漂移。
     */
    public static final Map<String, String> PARSE_PARAM_TIPS = Map.of(
            "chunk.maxChunks", "maxChunks",
            "chunk.maxImages", "maxImages",
            "parse.childSize", "childSize",
            "parse.ocrMinText", "ocrMinText",
            "parse.ocrDpi", "ocrDpi");


    /**
     * 文档列表
     */
    public List<AiDocument> list() {
        return list(null);
    }

    /**
     * 按知识库过滤的文档列表（KB 卡片点进后的文档管理页用）。
     * 默认库语义与检索侧一致：kb_id = kbId，且 kbId 为默认库时并上 kb_id IS NULL 的历史文档。
     * kbId 空 = 不过滤（全部文档）。
     */
    public List<AiDocument> list(String kbId) {
        LambdaQueryWrapper<AiDocument> wrapper = new LambdaQueryWrapper<>();
        if (kbId != null && !kbId.isBlank()) {
            wrapper.and(w -> {
                w.eq(AiDocument::getKbId, kbId);
                if (kbId.equals(defaultKbIdOf())) {
                    w.or().isNull(AiDocument::getKbId);
                }
            });
        }
        wrapper.orderByDesc(AiDocument::getCreateTime);
        return documentMapper.selectList(wrapper);
    }

    /** 默认知识库 ID（is_default=1 且未删除；查不到返回 null） */
    /** 默认知识库 ID（is_default=1 且未删除；查不到返回 null） */
    private String defaultKbIdOf() {
        return kbResolver.defaultKbId();
    }

    /** kb_id 为空的历史行归默认库（与上传/检索链路的口径一致）；默认库也不存在时才留空 */
    /** kb_id 为空的历史行归默认库（与上传/检索链路的口径一致）；默认库也不存在时才留空 */
    private String resolveOwnKb(Object rawKb, String defaultKbId) {
        return kbResolver.resolveOwnKb(rawKb, defaultKbId);
    }


    public void updateStatus(String docId, int status) {
        chunkService.updateStatus(docId, status);
    }


    public void batchDelete(List<String> ids) {
        chunkService.batchDelete(ids);
    }


    public void batchUpdateStatus(List<String> ids, int status) {
        chunkService.batchUpdateStatus(ids, status);
    }


    public void updateKnowledge(String id, String title, String content) {
        chunkService.updateKnowledge(id, title, content);
    }


    public void deleteKnowledge(String id) {
        chunkService.deleteKnowledge(id);
    }

    // ==================== 版本管理 ====================


    // ==================== 只读统计（实现见 DocumentStatsService） ====================

    public DocumentHealthVo healthReport() {
        return statsService.healthReport();
    }

    public Map<String, Long> statsHitCounts() {
        return statsService.statsHitCounts();
    }

    public Map<String, DocumentStatsService.HitStat> hitStatsByDoc() {
        return statsService.hitStatsByDoc();
    }

    public Map<String, String> docKbMap() {
        return statsService.docKbMap();
    }

    public Map<String, Long> recycleCountsByKb() {
        return statsService.recycleCountsByKb();
    }


    /**
     * 重解析（复用源文件重新走解析流程，实现见 DocumentReparseService）
     */
    public void reparse(String docId) {
        reparseService.reparse(docId);
    }


    public void runParseTask(String taskId, String docId) throws Exception {
        parsePipeline.runParseTask(taskId, docId);
    }

    /** 解析任务终态置失败（队列层收口时调用） */
    public void markParseFailed(String docId, String msg) {
        parsePipeline.markParseFailed(docId, msg);
    }

    /** 提交图片描述补齐任务（解析期视觉失败/超限的图后台补描述） */
    public void backfillImageDescriptions(String docId) {
        parsePipeline.backfillImageDescriptions(docId);
    }

    /** 解析参数内置默认值（面板展示用） */
    public Map<String, String> parseParamDefaults() {
        return parsePipeline.parseParamDefaults();
    }


    /** 解析队列统计（全平台口径） */
    public ParseQueueStatsVo queueStats() {
        return parseQueue.queueStats();
    }

    /**
     * 单库解析队列统计（文档管理页页头「排队 N / 执行 M」）：只看该库的任务。
     * 全局口径下别的库在跑也会显示在本库页头，用户读成「我上传的卡住了」。
     * 默认库口径与 {@link #list(String)} 一致：并上 kb_id 为空的历史文档任务。
     */
    public ParseQueueStatsVo queueStats(String kbId) {
        return queueView.queueStats(kbId);
    }

    /**
     * 终态失败（作废）解析任务清单：文档管理页「作废」胶囊下钻用。
     * 默认库口径与 {@link #list(String)} 一致：并上 kb_id 为空的历史任务。
     */
    public List<ParseDeadTaskVo> deadTasks(String kbId) {
        return queueView.deadTasks(kbId);
    }

    /** 删除一条作废/孤儿解析任务行（清理界面上「作废」计数里已无意义的记录） */
    public int deleteParseTask(String taskId) {
        return parseQueue.deleteTask(taskId);
    }

    /**
     * 按解析任务 ID 取所属文档（删除任务前校验管理权用）：任务行可能对应已删文档，
     * 此时返回 null，调用方据此放行「孤儿任务清理」。
     */
    public AiDocument getDocByTask(String taskId) {
        return queueView.getDocByTask(taskId);
    }


    // ==================== 文件管理 ====================


}
